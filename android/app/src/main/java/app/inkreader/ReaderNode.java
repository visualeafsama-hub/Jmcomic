package app.inkreader;

import android.app.Activity;
import android.os.Bundle;
import android.os.Build;
import android.graphics.Color;
import android.net.Uri;
import android.view.View;
import android.webkit.*;
import android.widget.Toast;
import org.json.JSONObject;
import java.io.*;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 安卓入口。装配本地阅读页面、作品请求和会话缓存，按打开及退出事件管理生命周期。 */
public final class ReaderNode extends Activity {
    private static final String HOST = "reader.invalid";
    private WebView web;
    private File root;
    private FavoriteShelf shelf;
    private volatile ReadingSession current;
    private final ExecutorService cleanup = Executors.newSingleThreadExecutor();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        shelf = new FavoriteShelf(getApplicationContext());
        root = new File(getCacheDir(), "reading");
        // 冷启动必须先清理上次被系统强制结束时遗留的作品。
        try { ReadingSession.erase(root); }
        catch (IOException e) { Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show(); finish(); return; }
        web = new WebView(this);
        setContentView(web);
        appearance(false);
        if (Build.VERSION.SDK_INT >= 35) {
            web.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        CookieManager.getInstance().setAcceptCookie(false);
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return true; }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                return localResource(r.getUrl());
            }
        });
        web.addJavascriptInterface(new Bridge(), "Ink");
        web.loadUrl("https://" + HOST + "/index.html");
    }

    private void appearance(boolean reading) {
        int color = Color.parseColor(reading ? "#181817" : "#F7F3E9");
        web.setBackgroundColor(color);
        getWindow().setStatusBarColor(color);
        getWindow().setNavigationBarColor(color);
        int flags = reading ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (!reading && Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
    }

    private WebResourceResponse localResource(Uri uri) {
        try {
            if (!"https".equals(uri.getScheme()) || !HOST.equals(uri.getHost())) throw new IOException();
            List<String> parts = uri.getPathSegments();
            InputStream input;
            String mime;
            if (parts.size() == 4 && parts.get(0).equals("pages")) {
                ReadingSession s = current;
                if (s == null || !s.token.equals(parts.get(1)) || !parts.get(2).matches("[0-9]{1,12}"))
                    throw new IOException();
                int index = Integer.parseInt(parts.get(3));
                mime = s.mime(parts.get(2), index);
                input = s.readPage(parts.get(2), index);
            } else if (parts.size() == 2 && parts.get(0).equals("covers")) {
                ReadingSession s = current;
                if (s == null || !s.token.equals(parts.get(1))) throw new IOException();
                mime = "image/jpeg";
                input = new ByteArrayInputStream(s.coverBytes());
            } else if (parts.size() == 2 && parts.get(0).equals("favorites") && parts.get(1).matches("[0-9]{1,12}")) {
                byte[] cover = shelf.cover(parts.get(1));
                if (cover == null) throw new IOException();
                mime = "image/jpeg";
                input = new ByteArrayInputStream(cover);
            } else {
                if (parts.size() != 1) throw new IOException();
                String name = parts.get(0);
                switch (name) {
                    case "index.html": mime = "text/html"; break;
                    case "reader.css": mime = "text/css"; break;
                    case "reader.js": mime = "application/javascript"; break;
                    case "strip.js": mime = "application/javascript"; break;
                    case "bookshop.webp": mime = "image/webp"; break;
                    default: throw new IOException();
                }
                input = getAssets().open(name);
            }
            return new WebResourceResponse(mime, mime.startsWith("image/") ? null : "UTF-8",
                200, "OK", Collections.singletonMap("Cache-Control", "no-store"), input);
        } catch (Exception e) {
            return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
        }
    }

    private void reply(int request, Object result, String error) {
        runOnUiThread(() -> {
            if (isDestroyed() || web == null) return;
            String payload = result == null ? "null" : result.toString();
            String msg = error == null ? "null" : JSONObject.quote(error);
            web.evaluateJavascript("window.inkReply(" + request + "," + payload + "," + msg + ")", null);
        });
    }

    private static String message(Exception e) {
        if (e instanceof java.net.UnknownHostException || e instanceof java.net.ConnectException)
            return "无法连接漫画源，请检查网络后重试";
        if (e instanceof java.net.SocketTimeoutException) return "漫画源响应超时，请重试";
        if (e instanceof IOException && e.getMessage() != null && e.getMessage().matches(".*[\\u4e00-\\u9fff].*"))
            return e.getMessage();
        return "暂时无法读取来源数据，请重试";
    }

    private final class Bridge {
        @JavascriptInterface public synchronized String open(String id) {
            if (!id.matches("[1-9][0-9]{0,11}") || current != null) return "";
            try { current = new ReadingSession(root, id); return current.token; }
            catch (IOException e) { return ""; }
        }

        @JavascriptInterface public void request(int request, String token, String action, String chapter, int index) {
            ReadingSession s = current;
            if (s == null || !s.token.equals(token)) { reply(request, null, "作品已关闭"); return; }
            try {
                s.workers.execute(() -> {
                    try {
                        s.checkOpen();
                        JSONObject data;
                        switch (action) {
                            case "album": data = s.album(); break;
                            case "cover": data = s.prepareCover(shelf); break;
                            case "chapter": data = s.chapter(chapter); break;
                            case "page": data = s.preparePage(chapter, index); break;
                            default: throw new IOException("未知阅读操作");
                        }
                        if (current == s) reply(request, data, null);
                    } catch (Exception e) { if (current == s) reply(request, null, message(e)); }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) { reply(request, null, "作品已关闭"); }
        }

        // 收藏变更与关闭请求在同一队列按点击顺序执行，避免退出时丢失刚保存的作品。
        @JavascriptInterface public void favorites(int request, String action, String token) {
            ReadingSession s = current;
            cleanup.execute(() -> {
                try {
                    if (!"list".equals(action)) {
                        if (s == null || !s.token.equals(token)) throw new IOException("作品已关闭");
                        switch (action) {
                            case "save":
                                shelf.save(s.albumId, s.album().getString("name"), s.coverBytes());
                                break;
                            case "remove": shelf.remove(s.albumId); break;
                            default: throw new IOException("未知收藏操作");
                        }
                    }
                    reply(request, shelf.list(), null);
                } catch (Exception e) { reply(request, null, "收藏读写失败，请重试"); }
            });
        }

        @JavascriptInterface public void close(int request, String token) {
            ReadingSession s = current;
            if (s == null || !s.token.equals(token)) { reply(request, null, "作品已关闭"); return; }
            cleanup.execute(() -> {
                try {
                    s.close();
                    current = null;
                    reply(request, null, null);
                } catch (IOException e) { reply(request, null, message(e)); }
            });
        }
        @JavascriptInterface public void theme(boolean dark) { runOnUiThread(() -> appearance(dark)); }
    }

    @Override public void onBackPressed() {
        if (web == null || current == null) { super.onBackPressed(); return; }
        web.evaluateJavascript("window.closeWork()", null);
    }

    @Override protected void onDestroy() {
        ReadingSession s = current;
        current = null;
        if (s != null) cleanup.execute(() -> {
            try { s.close(); } catch (IOException ignored) { /* 下次冷启动再次清理。 */ }
        });
        cleanup.execute(shelf::close);
        cleanup.shutdown();
        if (web != null) { web.removeJavascriptInterface("Ink"); web.destroy(); web = null; }
        super.onDestroy();
    }
}

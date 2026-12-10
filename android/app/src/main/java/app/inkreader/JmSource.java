package app.inkreader;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/** JM 移动端的公开作品目录和图片。接口版本与域名集中在此更新。 */
final class JmSource {
    private static final String[] API_HOSTS = {"www.cdnutc.cc", "www.cdngwc.net", "www.cdngwc.club"};
    private static final String[] IMAGE_HOSTS = {
        "cdn-msp.jmdanjonproxy.vip", "cdn-msp2.jmdanjonproxy.vip", "cdn-msp.jmapiproxy1.cc"
    };
    private static final String VERSION = "2.1.14";
    private static final String APP_FORMAT_KEY = "185Hcomic3PAPP7R";
    private static final int MAX_IMAGE_BYTES = 24 * 1024 * 1024;
    private final ReadingSession session;
    private volatile int imageHostIndex;
    private volatile int apiHostIndex;
    private String catalogCover;

    private static final class HttpFailure extends IOException {
        final int status;
        HttpFailure(int status) { super("来源返回 HTTP " + status); this.status = status; }
        boolean isFinal() { return status >= 400 && status < 500; }
    }

    JmSource(ReadingSession session) { this.session = session; }

    private byte[] get(String url, String timestamp, String formatKey, int limit) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(6500);
        conn.setReadTimeout(14000);
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("User-Agent", "InkReader/0.1 (Android)");
        if (timestamp != null) {
            conn.setRequestProperty("token", md5(timestamp + formatKey));
            conn.setRequestProperty("tokenparam", timestamp + "," + VERSION);
        }
        session.track(conn);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new HttpFailure(code);
            try (InputStream input = conn.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] block = new byte[16384];
                int count;
                while ((count = input.read(block)) != -1) {
                    session.checkOpen();
                    if (output.size() + count > limit) throw new IOException("页面超过大小限制");
                    output.write(block, 0, count);
                }
                return output.toByteArray();
            }
        } finally {
            session.untrack(conn);
            conn.disconnect();
        }
    }

    private JSONObject details(String kind, String id) throws Exception {
        int first = apiHostIndex;
        IOException last = null;
        for (int i = 0; i < API_HOSTS.length; i++) {
            session.checkOpen();
            int index = (first + i) % API_HOSTS.length;
            try {
                JSONObject item = fetchDetail(API_HOSTS[index], kind, id);
                JSONArray images = item.optJSONArray("images");
                // 部分节点有标题却缺页表，同一作品可从其余目录节点取得完整章节。
                if ("chapter".equals(kind) && (images == null || images.length() == 0)) {
                    last = new IOException("此章节没有可用页面");
                    continue;
                }
                apiHostIndex = index;
                return item;
            } catch (HttpFailure e) {
                if (e.isFinal()) throw e;
                last = e;
            } catch (java.net.SocketException | java.net.SocketTimeoutException | java.net.UnknownHostException e) {
                last = e;
            }
        }
        throw last;
    }

    private JSONObject fetchDetail(String host, String kind, String id) throws Exception {
        String ts = Long.toString(System.currentTimeMillis() / 1000);
        byte[] body = get("https://" + host + "/" + kind + "?id=" + id, ts, APP_FORMAT_KEY, 4 << 20);
        JSONObject envelope = new JSONObject(new String(body, StandardCharsets.UTF_8));
        if (envelope.optInt("code") != 200) throw new IOException("来源未能提供该作品");
        Object data = envelope.opt("data");
        if (!(data instanceof String) || ((String) data).isEmpty())
            throw new IOException("未找到该编号的作品");
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        byte[] key = md5(ts + APP_FORMAT_KEY).getBytes(StandardCharsets.US_ASCII);
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
        byte[] plain = cipher.doFinal(Base64.decode((String) data, Base64.DEFAULT));
        String json = new String(plain, StandardCharsets.UTF_8).trim();
        if (!json.startsWith("{")) throw new IOException("未找到该编号的作品");
        JSONObject item = new JSONObject(json);
        if (item.optString("name").isEmpty() || !id.equals(item.optString("id")))
            throw new IOException("未找到该编号的作品");
        return item;
    }

    JSONObject album(String id) throws Exception {
        JSONObject item = details("album", id);
        // 部分作品提供独立封面文件名；其余按图床的作品编号规则读取。
        String image = Uri.parse(item.optString("image")).getLastPathSegment();
        if (image != null && image.matches("[A-Za-z0-9_-]+\\.(?i:jpe?g|png|webp)"))
            catalogCover = image;
        ArrayList<JSONObject> rows = new ArrayList<>();
        JSONArray series = item.optJSONArray("series");
        for (int i = 0; series != null && i < series.length(); i++) {
            JSONObject ch = series.getJSONObject(i);
            if (ch.optString("id").matches("[0-9]{1,12}")) rows.add(ch);
        }
        rows.sort(Comparator.comparingInt(ch -> ch.optInt("sort")));
        if (rows.isEmpty()) rows.add(new JSONObject().put("id", id).put("name", "全一话"));
        JSONArray chapters = new JSONArray();
        for (JSONObject ch : rows) chapters.put(new JSONObject().put("id", ch.getString("id"))
            .put("name", ch.optString("name").trim()));
        JSONArray authors = item.optJSONArray("author");
        StringBuilder author = new StringBuilder();
        for (int i = 0; authors != null && i < authors.length(); i++) {
            if (i > 0) author.append(" / ");
            author.append(authors.optString(i));
        }
        return new JSONObject().put("id", id).put("name", item.getString("name"))
            .put("author", author.toString()).put("chapters", chapters);
    }

    JSONObject chapter(String id) throws Exception {
        JSONObject item = details("chapter", id);
        JSONArray files = item.optJSONArray("images");
        if (files == null || files.length() == 0) throw new IOException("此章节没有可用页面");
        long threshold = item.optLong("scramble_id", 0);
        if (threshold <= 0) {
            String ts = Long.toString(System.currentTimeMillis() / 1000);
            String path = "/chapter_view_template?id=" + id + "&mode=vertical&page=0&app_img_shunt=1&express=off&v=" + ts;
            String html = new String(get("https://" + API_HOSTS[apiHostIndex] + path, ts, "18comicAPPContent", 4 << 20), StandardCharsets.UTF_8);
            java.util.regex.Matcher match = java.util.regex.Pattern.compile("scramble_id\\s*=\\s*(\\d+)").matcher(html);
            threshold = match.find() ? Long.parseLong(match.group(1)) : 220980;
        }
        JSONArray slices = new JSONArray();
        long chapter = Long.parseLong(id);
        for (int i = 0; i < files.length(); i++) {
            String file = files.getString(i);
            int dot = file.lastIndexOf('.');
            if (dot < 1 || file.contains("/") || file.contains("\\")) throw new IOException("来源页名异常");
            int bands = 0;
            if (chapter >= threshold && !file.toLowerCase(Locale.ROOT).endsWith(".gif")) {
                if (chapter < 268850) bands = 10;
                else {
                    String digest = md5(id + file.substring(0, dot));
                    bands = 2 + 2 * (digest.charAt(31) % (chapter < 421926 ? 10 : 8));
                }
            }
            slices.put(bands);
        }
        return new JSONObject().put("id", id).put("name", item.getString("name"))
            .put("files", files).put("slices", slices);
    }

    byte[] page(String chapter, String filename) throws Exception {
        return image("/media/photos/" + chapter + "/" + Uri.encode(filename));
    }

    byte[] cover(String id) throws Exception {
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        if (catalogCover != null) names.add(catalogCover);
        names.add(id + "_3x4.jpg");
        names.add(id + ".jpg");
        for (String name : names) {
            byte[] raw;
            try { raw = image("/media/albums/" + name); }
            catch (HttpFailure e) { if (e.status == 404) continue; throw e; }
            // 只保留书架需要的尺寸，确保一张封面可完整放入 SQLite 的游标窗口。
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, opt);
            int largest = Math.max(opt.outWidth, opt.outHeight);
            opt.inJustDecodeBounds = false;
            opt.inSampleSize = 1;
            while (largest / opt.inSampleSize > 768) opt.inSampleSize *= 2;
            Bitmap bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.length, opt);
            if (bitmap == null) throw new IOException("无法解码作品封面");
            try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)) throw new IOException("无法保存封面");
                return out.toByteArray();
            } finally { bitmap.recycle(); }
        }
        throw new IOException("来源未提供此作品的封面");
    }

    private byte[] image(String path) throws Exception {
        int first = imageHostIndex;
        IOException last = null;
        for (int i = 0; i < IMAGE_HOSTS.length; i++) {
            session.checkOpen();
            int index = (first + i) % IMAGE_HOSTS.length;
            try {
                byte[] bytes = get("https://" + IMAGE_HOSTS[index] + path, null, null, MAX_IMAGE_BYTES);
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("图源未返回图片");
                imageHostIndex = index;
                return bytes;
            } catch (IOException e) {
                if (e instanceof HttpFailure && ((HttpFailure) e).isFinal()) throw e;
                last = e;
            }
        }
        throw last;
    }

    private static String md5(String value) throws Exception {
        byte[] bytes = MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8));
        char[] hex = "0123456789abcdef".toCharArray();
        StringBuilder result = new StringBuilder(32);
        for (byte b : bytes) result.append(hex[(b & 255) >>> 4]).append(hex[b & 15]);
        return result.toString();
    }
}

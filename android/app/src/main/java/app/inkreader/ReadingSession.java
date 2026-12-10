package app.inkreader;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 一次打开作品拥有独立目录、请求和章节索引。关闭后，迟到的下载无法写回。 */
final class ReadingSession {
    final String token = UUID.randomUUID().toString();
    final ExecutorService workers = Executors.newFixedThreadPool(3);
    final String albumId;
    private final File directory;
    private final JmSource source = new JmSource(this);
    private final Set<HttpURLConnection> requests = new HashSet<>();
    private final ConcurrentHashMap<String, JSONObject> chapters = new ConcurrentHashMap<>();
    private volatile JSONObject album;
    private volatile byte[] cover;
    private volatile boolean closed;

    ReadingSession(File root, String id) throws IOException {
        albumId = id;
        directory = new File(root, token);
        if (!directory.mkdirs()) throw new IOException("无法创建临时阅读目录");
    }

    void checkOpen() throws IOException {
        if (closed || Thread.currentThread().isInterrupted()) throw new IOException("作品已关闭");
    }

    synchronized void track(HttpURLConnection connection) throws IOException {
        checkOpen();
        requests.add(connection);
    }

    synchronized void untrack(HttpURLConnection connection) { requests.remove(connection); }

    JSONObject album() throws Exception {
        if (album == null) album = source.album(albumId);
        return album;
    }

    JSONObject prepareCover(FavoriteShelf shelf) throws Exception {
        if (cover == null) {
            byte[] bytes = shelf.cover(albumId);
            if (bytes == null) {
                album();
                bytes = source.cover(albumId);
            }
            checkOpen();
            cover = bytes;
        }
        return new JSONObject().put("url", "/covers/" + token);
    }

    byte[] coverBytes() throws IOException {
        checkOpen();
        byte[] bytes = cover;
        if (bytes == null) throw new IOException("请先加载作品封面");
        return bytes;
    }

    JSONObject chapter(String id) throws Exception {
        JSONObject cached = chapters.get(id);
        if (cached != null) return cached;
        JSONArray entries = album().getJSONArray("chapters");
        for (int i = 0; i < entries.length(); i++) {
            if (entries.getJSONObject(i).getString("id").equals(id)) {
                JSONObject info = source.chapter(id);
                chapters.put(id, info);
                return info;
            }
        }
        throw new IOException("章节不属于当前作品");
    }

    JSONObject preparePage(String id, int index) throws Exception {
        JSONObject info = chapter(id);
        String filename = info.getJSONArray("files").getString(index);
        File page = new File(directory, id + "-" + index);
        if (!page.isFile()) {
            byte[] bytes = source.page(id, filename);
            // 共用提交锁，清理与最终重命名互斥。半页文件不会被阅读器打开。
            synchronized (this) {
                checkOpen();
                if (!page.isFile()) {
                    File temp = File.createTempFile("page", ".part", directory);
                    try (FileOutputStream out = new FileOutputStream(temp)) { out.write(bytes); }
                    if (!temp.renameTo(page)) throw new IOException("缓存空间不足或写入失败");
                }
            }
        }
        return new JSONObject().put("url", "/pages/" + token + "/" + id + "/" + index);
    }

    synchronized InputStream readPage(String id, int index) throws IOException {
        checkOpen();
        return new FileInputStream(new File(directory, id + "-" + index));
    }

    String mime(String id, int index) throws Exception {
        String name = chapters.get(id).getJSONArray("files").getString(index);
        String type = java.net.URLConnection.guessContentTypeFromName(name);
        return type == null ? "image/webp" : type;
    }

    void close() throws IOException {
        HttpURLConnection[] active;
        synchronized (this) {
            closed = true;
            active = requests.toArray(new HttpURLConnection[0]);
        }
        workers.shutdownNow();
        for (HttpURLConnection connection : active) connection.disconnect();
        erase(directory);
    }

    static void erase(File file) throws IOException {
        if (!file.exists()) return;
        if (file.isDirectory()) {
            File[] entries = file.listFiles();
            if (entries == null) throw new IOException("无法读取临时目录");
            for (File entry : entries) erase(entry);
        }
        if (!file.delete() && file.exists()) throw new IOException("临时文件清理失败");
    }
}

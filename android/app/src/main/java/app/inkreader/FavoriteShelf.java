package app.inkreader;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** 本地收藏。封面与书目信息写入同一行，关闭阅读会话或系统回收缓存均不影响收藏。 */
final class FavoriteShelf extends SQLiteOpenHelper {
    FavoriteShelf(Context context) { super(context, "favorites.db", null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE favorites (id TEXT PRIMARY KEY, title TEXT NOT NULL, "
            + "cover BLOB NOT NULL, saved_at INTEGER NOT NULL)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("不支持的收藏数据库版本");
    }

    JSONArray list() throws JSONException {
        JSONArray entries = new JSONArray();
        try (Cursor rows = getReadableDatabase().rawQuery(
            "SELECT id, title FROM favorites ORDER BY saved_at DESC, id", null)) {
            while (rows.moveToNext()) entries.put(new JSONObject()
                .put("id", rows.getString(0)).put("name", rows.getString(1)));
        }
        return entries;
    }

    byte[] cover(String id) {
        try (Cursor rows = getReadableDatabase().rawQuery(
            "SELECT cover FROM favorites WHERE id = ?", new String[]{id})) {
            return rows.moveToFirst() ? rows.getBlob(0) : null;
        }
    }

    void save(String id, String name, byte[] cover) {
        ContentValues row = new ContentValues();
        row.put("id", id);
        row.put("title", name);
        row.put("cover", cover);
        row.put("saved_at", System.currentTimeMillis());
        getWritableDatabase().replaceOrThrow("favorites", null, row);
    }

    void remove(String id) {
        getWritableDatabase().delete("favorites", "id = ?", new String[]{id});
    }
}

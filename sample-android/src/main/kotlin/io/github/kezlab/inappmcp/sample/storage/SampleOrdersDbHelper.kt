package io.github.kezlab.inappmcp.sample.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class SampleOrdersDbHelper(context: Context) : SQLiteOpenHelper(context, "sample_orders.db", null, 1) {
  override fun onCreate(db: SQLiteDatabase) {
    db.execSQL(
      """
      CREATE TABLE orders (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        code TEXT NOT NULL,
        status TEXT NOT NULL,
        total_krw INTEGER NOT NULL
      )
      """.trimIndent(),
    )
    db.execSQL("INSERT INTO orders (code, status, total_krw) VALUES ('ORD-1001', 'PAID', 39000)")
    db.execSQL("INSERT INTO orders (code, status, total_krw) VALUES ('ORD-1002', 'SHIPPING', 72000)")
  }

  override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

  fun countOrders(): Int {
    readableDatabase.rawQuery("SELECT COUNT(*) FROM orders", null).use { cursor ->
      return if (cursor.moveToFirst()) cursor.getInt(0) else 0
    }
  }
}

@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import app.cash.sqldelight.Query
import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import kotlin.Any
import kotlin.ByteArray
import kotlin.Long
import kotlin.String

public class AssetQueries(
  driver: SqlDriver,
) : TransacterImpl(driver) {
  public fun countAssets(): Query<Long> = Query(-1_175_447_797, arrayOf("asset"), driver, "Asset.sq", "countAssets", "SELECT COUNT(*) FROM asset") { cursor ->
    cursor.getLong(0)!!
  }

  public fun <T : Any> selectByAsset(asset_id: ByteArray, mapper: (
    id: ByteArray,
    asset_id: ByteArray,
    device_id: String,
    path: String,
    root_id: String,
    kind: String,
    is_primary: Long,
    is_missing: Long,
    size: Long,
    mtime_sec: Long,
    last_seen_run: Long,
  ) -> T): Query<T> = SelectByAssetQuery(asset_id) { cursor ->
    mapper(
      cursor.getBytes(0)!!,
      cursor.getBytes(1)!!,
      cursor.getString(2)!!,
      cursor.getString(3)!!,
      cursor.getString(4)!!,
      cursor.getString(5)!!,
      cursor.getLong(6)!!,
      cursor.getLong(7)!!,
      cursor.getLong(8)!!,
      cursor.getLong(9)!!,
      cursor.getLong(10)!!
    )
  }

  public fun selectByAsset(asset_id: ByteArray): Query<Asset_location> = selectByAsset(asset_id, ::Asset_location)

  private inner class SelectByAssetQuery<out T : Any>(
    public val asset_id: ByteArray,
    mapper: (SqlCursor) -> T,
  ) : Query<T>(mapper) {
    override fun addListener(listener: Query.Listener) {
      driver.addListener("asset_location", listener = listener)
    }

    override fun removeListener(listener: Query.Listener) {
      driver.removeListener("asset_location", listener = listener)
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> = driver.executeQuery(-2_006_464_618, """SELECT asset_location.id, asset_location.asset_id, asset_location.device_id, asset_location.path, asset_location.root_id, asset_location.kind, asset_location.is_primary, asset_location.is_missing, asset_location.size, asset_location.mtime_sec, asset_location.last_seen_run FROM asset_location WHERE asset_id = ? ORDER BY path""", mapper, 1) {
      var parameterIndex = 0
      bindBytes(parameterIndex++, asset_id)
    }

    override fun toString(): String = "Asset.sq:selectByAsset"
  }
}

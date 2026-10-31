@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import io.github.universalprogressions.nexus.spike.db.sqldelight.newInstance
import io.github.universalprogressions.nexus.spike.db.sqldelight.schema
import kotlin.String
import kotlin.Unit
import kotlin.collections.List

public interface SpikeDb : Transacter {
  public val assetQueries: AssetQueries

  public val searchQueries: SearchQueries

  public companion object {
    public val Schema: SqlSchema<QueryResult.Value<Unit>>
      get() = SpikeDb::class.schema

    public operator fun invoke(driver: SqlDriver): SpikeDb = SpikeDb::class.newInstance(driver)

    public fun allTableNames(): List<String> = listOf("accepted_tagging", "asset", "asset_location", "asset_with_primary_path", "collection", "collection_member", "tag", "tag_alias", "tagging", "work", "work_asset", "work_edge")
  }
}

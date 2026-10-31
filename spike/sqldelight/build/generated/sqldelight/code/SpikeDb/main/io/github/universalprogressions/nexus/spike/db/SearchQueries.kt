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

public class SearchQueries(
  driver: SqlDriver,
) : TransacterImpl(driver) {
  public fun selectAssetsWithAllTags(tag_id: ByteArray, tag_id_: ByteArray): Query<ByteArray> = SelectAssetsWithAllTagsQuery(tag_id, tag_id_) { cursor ->
    cursor.getBytes(0)!!
  }

  public fun <T : Any> selectAssetsExcludingTag(
    tag_id: ByteArray,
    `value`: Long,
    mapper: (asset_id: ByteArray, primary_path: String?) -> T,
  ): Query<T> = SelectAssetsExcludingTagQuery(tag_id, value) { cursor ->
    mapper(
      cursor.getBytes(0)!!,
      cursor.getString(1)
    )
  }

  public fun selectAssetsExcludingTag(tag_id: ByteArray, value_: Long): Query<SelectAssetsExcludingTag> = selectAssetsExcludingTag(tag_id, value_, ::SelectAssetsExcludingTag)

  public fun <T : Any> selectAssetsPageAfter(
    indexed_at: Long,
    indexed_at_: Long,
    asset_id: ByteArray,
    `value`: Long,
    mapper: (
      asset_id: ByteArray,
      indexed_at: Long,
      primary_path: String?,
    ) -> T,
  ): Query<T> = SelectAssetsPageAfterQuery(indexed_at, indexed_at_, asset_id, value) { cursor ->
    mapper(
      cursor.getBytes(0)!!,
      cursor.getLong(1)!!,
      cursor.getString(2)
    )
  }

  public fun selectAssetsPageAfter(
    indexed_at: Long,
    indexed_at_: Long,
    asset_id: ByteArray,
    value_: Long,
  ): Query<SelectAssetsPageAfter> = selectAssetsPageAfter(indexed_at, indexed_at_, asset_id, value_, ::SelectAssetsPageAfter)

  public fun <T : Any> selectTagPrefix(
    prefix: String,
    limit: Long,
    mapper: (
      id: ByteArray,
      name: String,
      category: String,
    ) -> T,
  ): Query<T> = SelectTagPrefixQuery(prefix, limit) { cursor ->
    mapper(
      cursor.getBytes(0)!!,
      cursor.getString(1)!!,
      cursor.getString(2)!!
    )
  }

  public fun selectTagPrefix(prefix: String, limit: Long): Query<SelectTagPrefix> = selectTagPrefix(prefix, limit, ::SelectTagPrefix)

  public fun <T : Any> resolveTagByNameOrAlias(input: String, mapper: (id: ByteArray, name: String) -> T): Query<T> = ResolveTagByNameOrAliasQuery(input) { cursor ->
    mapper(
      cursor.getBytes(0)!!,
      cursor.getString(1)!!
    )
  }

  public fun resolveTagByNameOrAlias(input: String): Query<ResolveTagByNameOrAlias> = resolveTagByNameOrAlias(input, ::ResolveTagByNameOrAlias)

  private inner class SelectAssetsWithAllTagsQuery<out T : Any>(
    public val tag_id: ByteArray,
    public val tag_id_: ByteArray,
    mapper: (SqlCursor) -> T,
  ) : Query<T>(mapper) {
    override fun addListener(listener: Query.Listener) {
      driver.addListener("tagging", listener = listener)
    }

    override fun removeListener(listener: Query.Listener) {
      driver.removeListener("tagging", listener = listener)
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> = driver.executeQuery(-557_451_544, """
    |SELECT t.target_id
    |FROM accepted_tagging AS t
    |WHERE t.target_kind = 'asset'
    |  AND t.tag_id IN (?, ?)
    |GROUP BY t.target_id
    |HAVING COUNT(DISTINCT t.tag_id) = 2
    """.trimMargin(), mapper, 2) {
      var parameterIndex = 0
      bindBytes(parameterIndex++, tag_id)
      bindBytes(parameterIndex++, tag_id_)
    }

    override fun toString(): String = "Search.sq:selectAssetsWithAllTags"
  }

  private inner class SelectAssetsExcludingTagQuery<out T : Any>(
    public val tag_id: ByteArray,
    public val `value`: Long,
    mapper: (SqlCursor) -> T,
  ) : Query<T>(mapper) {
    override fun addListener(listener: Query.Listener) {
      driver.addListener("asset", "asset_location", "tagging", listener = listener)
    }

    override fun removeListener(listener: Query.Listener) {
      driver.removeListener("asset", "asset_location", "tagging", listener = listener)
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> = driver.executeQuery(-1_343_191_729, """
    |SELECT v.asset_id, v.primary_path
    |FROM asset_with_primary_path AS v
    |WHERE NOT EXISTS (
    |    SELECT 1 FROM accepted_tagging AS t
    |    WHERE t.target_kind = 'asset'
    |      AND t.target_id = v.asset_id
    |      AND t.tag_id = ?
    |)
    |ORDER BY v.indexed_at DESC, v.asset_id DESC
    |LIMIT ?
    """.trimMargin(), mapper, 2) {
      var parameterIndex = 0
      bindBytes(parameterIndex++, tag_id)
      bindLong(parameterIndex++, value)
    }

    override fun toString(): String = "Search.sq:selectAssetsExcludingTag"
  }

  private inner class SelectAssetsPageAfterQuery<out T : Any>(
    public val indexed_at: Long,
    public val indexed_at_: Long,
    public val asset_id: ByteArray,
    public val `value`: Long,
    mapper: (SqlCursor) -> T,
  ) : Query<T>(mapper) {
    override fun addListener(listener: Query.Listener) {
      driver.addListener("asset", "asset_location", listener = listener)
    }

    override fun removeListener(listener: Query.Listener) {
      driver.removeListener("asset", "asset_location", listener = listener)
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> = driver.executeQuery(-1_741_315_391, """
    |SELECT v.asset_id, v.indexed_at, v.primary_path
    |FROM asset_with_primary_path AS v
    |WHERE v.indexed_at < ?
    |   OR (v.indexed_at = ? AND v.asset_id < ?)
    |ORDER BY v.indexed_at DESC, v.asset_id DESC
    |LIMIT ?
    """.trimMargin(), mapper, 4) {
      var parameterIndex = 0
      bindLong(parameterIndex++, indexed_at)
      bindLong(parameterIndex++, indexed_at_)
      bindBytes(parameterIndex++, asset_id)
      bindLong(parameterIndex++, value)
    }

    override fun toString(): String = "Search.sq:selectAssetsPageAfter"
  }

  private inner class SelectTagPrefixQuery<out T : Any>(
    public val prefix: String,
    public val limit: Long,
    mapper: (SqlCursor) -> T,
  ) : Query<T>(mapper) {
    override fun addListener(listener: Query.Listener) {
      driver.addListener("tag", listener = listener)
    }

    override fun removeListener(listener: Query.Listener) {
      driver.removeListener("tag", listener = listener)
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> = driver.executeQuery(-1_664_260_477, """
    |SELECT id, name, category
    |FROM tag
    |WHERE name LIKE ? || '%' AND is_deprecated = 0
    |ORDER BY name
    |LIMIT ?
    """.trimMargin(), mapper, 2) {
      var parameterIndex = 0
      bindString(parameterIndex++, prefix)
      bindLong(parameterIndex++, limit)
    }

    override fun toString(): String = "Search.sq:selectTagPrefix"
  }

  private inner class ResolveTagByNameOrAliasQuery<out T : Any>(
    public val input: String,
    mapper: (SqlCursor) -> T,
  ) : Query<T>(mapper) {
    override fun addListener(listener: Query.Listener) {
      driver.addListener("tag", "tag_alias", listener = listener)
    }

    override fun removeListener(listener: Query.Listener) {
      driver.removeListener("tag", "tag_alias", listener = listener)
    }

    override fun <R> execute(mapper: (SqlCursor) -> QueryResult<R>): QueryResult<R> = driver.executeQuery(-1_745_241_296, """
    |SELECT t.id, t.name
    |FROM tag AS t
    |WHERE t.name = ?
    |UNION
    |SELECT t.id, t.name
    |FROM tag_alias AS a
    |JOIN tag AS t ON t.id = a.tag_id
    |WHERE a.alias = ?
    """.trimMargin(), mapper, 2) {
      var parameterIndex = 0
      bindString(parameterIndex++, input)
      bindString(parameterIndex++, input)
    }

    override fun toString(): String = "Search.sq:resolveTagByNameOrAlias"
  }
}

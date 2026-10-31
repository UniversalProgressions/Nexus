@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db.sqldelight

import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import io.github.universalprogressions.nexus.spike.db.AssetQueries
import io.github.universalprogressions.nexus.spike.db.SearchQueries
import io.github.universalprogressions.nexus.spike.db.SpikeDb
import kotlin.Long
import kotlin.Unit
import kotlin.reflect.KClass

internal val KClass<SpikeDb>.schema: SqlSchema<QueryResult.Value<Unit>>
  get() = SpikeDbImpl.Schema

internal fun KClass<SpikeDb>.newInstance(driver: SqlDriver): SpikeDb = SpikeDbImpl(driver)

private class SpikeDbImpl(
  driver: SqlDriver,
) : TransacterImpl(driver),
    SpikeDb {
  override val assetQueries: AssetQueries = AssetQueries(driver)

  override val searchQueries: SearchQueries = SearchQueries(driver)

  public object Schema : SqlSchema<QueryResult.Value<Unit>> {
    override val version: Long
      get() = 1

    override fun create(driver: SqlDriver): QueryResult.Value<Unit> {
      driver.execute(null, """
          |CREATE TABLE asset (
          |    id          BLOB NOT NULL PRIMARY KEY,
          |    content_hash BLOB NOT NULL,
          |    indexed_at  INTEGER NOT NULL,
          |    forgotten_at INTEGER,
          |    byte_size   INTEGER NOT NULL DEFAULT 0,
          |    media_kind  TEXT NOT NULL DEFAULT 'image'
          |) WITHOUT ROWID
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE asset_location (
          |    id          BLOB NOT NULL PRIMARY KEY,
          |    asset_id    BLOB NOT NULL REFERENCES asset(id) ON DELETE CASCADE,
          |    device_id   TEXT NOT NULL,
          |    path        TEXT NOT NULL,
          |    root_id     TEXT NOT NULL,
          |    kind        TEXT NOT NULL DEFAULT 'original',
          |    is_primary  INTEGER NOT NULL DEFAULT 0,
          |    is_missing  INTEGER NOT NULL DEFAULT 0,
          |    size        INTEGER NOT NULL,
          |    mtime_sec   INTEGER NOT NULL,
          |    last_seen_run INTEGER NOT NULL DEFAULT 0
          |) WITHOUT ROWID
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE tag (
          |    id          BLOB NOT NULL PRIMARY KEY,
          |    name        TEXT NOT NULL,
          |    category    TEXT NOT NULL DEFAULT 'general',
          |    is_deprecated INTEGER NOT NULL DEFAULT 0,
          |    created_at  INTEGER NOT NULL
          |) WITHOUT ROWID
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE tag_alias (
          |    alias       TEXT NOT NULL PRIMARY KEY,
          |    tag_id      BLOB NOT NULL REFERENCES tag(id) ON DELETE CASCADE
          |) WITHOUT ROWID
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE tagging (
          |    target_kind TEXT NOT NULL,      -- 'asset' | 'work'
          |    target_id   BLOB NOT NULL,
          |    tag_id      BLOB NOT NULL REFERENCES tag(id) ON DELETE CASCADE,
          |    source      TEXT NOT NULL,      -- 'manual' | 'import' | 'ai'
          |    review      TEXT NOT NULL,      -- 'pending' | 'accepted' | 'rejected'
          |    created_at  INTEGER NOT NULL,
          |    PRIMARY KEY (target_kind, target_id, tag_id, source)
          |) WITHOUT ROWID
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE work (
          |    id          BLOB NOT NULL PRIMARY KEY,
          |    title       TEXT NOT NULL,
          |    work_kind   TEXT NOT NULL DEFAULT 'standalone',
          |    created_at  INTEGER NOT NULL
          |) WITHOUT ROWID
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE work_edge (
          |    parent_id   BLOB NOT NULL REFERENCES work(id) ON DELETE CASCADE,
          |    child_id    BLOB NOT NULL REFERENCES work(id) ON DELETE CASCADE,
          |    position_hint INTEGER NOT NULL DEFAULT 0,
          |    PRIMARY KEY (parent_id, child_id)
          |) WITHOUT ROWID
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE work_asset (
          |    work_id     BLOB NOT NULL REFERENCES work(id) ON DELETE CASCADE,
          |    asset_id    BLOB NOT NULL REFERENCES asset(id) ON DELETE CASCADE,
          |    role        TEXT NOT NULL DEFAULT 'page',
          |    PRIMARY KEY (work_id, asset_id, role)
          |) WITHOUT ROWID
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE collection (
          |    id          BLOB NOT NULL PRIMARY KEY,
          |    name        TEXT NOT NULL,
          |    cover_asset_id BLOB REFERENCES asset(id) ON DELETE SET NULL,
          |    created_at  INTEGER NOT NULL
          |) WITHOUT ROWID
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE TABLE collection_member (
          |    collection_id BLOB NOT NULL REFERENCES collection(id) ON DELETE CASCADE,
          |    member_kind   TEXT NOT NULL,
          |    member_id     BLOB NOT NULL,
          |    added_at      INTEGER NOT NULL,
          |    PRIMARY KEY (collection_id, member_kind, member_id)
          |) WITHOUT ROWID
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE VIEW asset_with_primary_path AS
          |SELECT
          |    a.id            AS asset_id,
          |    a.content_hash  AS content_hash,
          |    a.indexed_at    AS indexed_at,
          |    a.media_kind    AS media_kind,
          |    l.path          AS primary_path
          |FROM asset AS a
          |LEFT JOIN asset_location AS l
          |    ON l.asset_id = a.id AND l.is_primary = 1 AND l.is_missing = 0
          |WHERE a.forgotten_at IS NULL
          """.trimMargin(), 0)
      driver.execute(null, """
          |CREATE VIEW accepted_tagging AS
          |SELECT target_kind, target_id, tag_id, source
          |FROM tagging
          |WHERE review = 'accepted'
          """.trimMargin(), 0)
      driver.execute(null, "CREATE UNIQUE INDEX asset_hash ON asset(content_hash)", 0)
      driver.execute(null, "CREATE INDEX asset_indexed_at ON asset(indexed_at DESC) WHERE forgotten_at IS NULL", 0)
      driver.execute(null, "CREATE UNIQUE INDEX location_device_path ON asset_location(device_id, path)", 0)
      driver.execute(null, "CREATE INDEX location_asset ON asset_location(asset_id)", 0)
      driver.execute(null, """
          |CREATE UNIQUE INDEX location_one_primary
          |    ON asset_location(asset_id) WHERE is_primary = 1
          """.trimMargin(), 0)
      driver.execute(null, "CREATE INDEX location_stale ON asset_location(root_id, last_seen_run)", 0)
      driver.execute(null, "CREATE UNIQUE INDEX tag_name ON tag(name)", 0)
      driver.execute(null, """
          |CREATE INDEX tagging_accepted ON tagging(tag_id, target_kind, target_id)
          |    WHERE review = 'accepted'
          """.trimMargin(), 0)
      driver.execute(null, "CREATE INDEX tagging_target ON tagging(target_kind, target_id)", 0)
      driver.execute(null, "CREATE INDEX work_edge_child ON work_edge(child_id)", 0)
      driver.execute(null, "CREATE INDEX work_asset_asset ON work_asset(asset_id)", 0)
      return QueryResult.Unit
    }

    override fun migrate(
      driver: SqlDriver,
      oldVersion: Long,
      newVersion: Long,
      vararg callbacks: AfterVersion,
    ): QueryResult.Value<Unit> = QueryResult.Unit
  }
}

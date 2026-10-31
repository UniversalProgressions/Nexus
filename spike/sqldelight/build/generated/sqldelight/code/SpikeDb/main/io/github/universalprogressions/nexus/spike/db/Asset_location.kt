@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.Long
import kotlin.String

public data class Asset_location(
  public val id: ByteArray,
  public val asset_id: ByteArray,
  public val device_id: String,
  public val path: String,
  public val root_id: String,
  public val kind: String,
  public val is_primary: Long,
  public val is_missing: Long,
  public val size: Long,
  public val mtime_sec: Long,
  public val last_seen_run: Long,
)

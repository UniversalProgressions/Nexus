@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.Long
import kotlin.String

public data class Asset_with_primary_path(
  public val asset_id: ByteArray,
  public val content_hash: ByteArray,
  public val indexed_at: Long,
  public val media_kind: String,
  public val primary_path: String?,
)

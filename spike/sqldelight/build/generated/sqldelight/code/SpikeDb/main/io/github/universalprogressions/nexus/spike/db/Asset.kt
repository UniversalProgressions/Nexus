@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.Long
import kotlin.String

public data class Asset(
  public val id: ByteArray,
  public val content_hash: ByteArray,
  public val indexed_at: Long,
  public val forgotten_at: Long?,
  public val byte_size: Long,
  public val media_kind: String,
)

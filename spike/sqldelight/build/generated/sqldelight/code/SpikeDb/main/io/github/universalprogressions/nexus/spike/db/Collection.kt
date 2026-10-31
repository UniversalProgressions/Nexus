@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.Long
import kotlin.String

public data class Collection(
  public val id: ByteArray,
  public val name: String,
  public val cover_asset_id: ByteArray?,
  public val created_at: Long,
)

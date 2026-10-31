@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.Long
import kotlin.String

public data class Tag(
  public val id: ByteArray,
  public val name: String,
  public val category: String,
  public val is_deprecated: Long,
  public val created_at: Long,
)

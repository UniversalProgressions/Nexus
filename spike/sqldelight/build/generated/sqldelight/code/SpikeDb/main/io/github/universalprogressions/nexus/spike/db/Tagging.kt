@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.Long
import kotlin.String

public data class Tagging(
  public val target_kind: String,
  public val target_id: ByteArray,
  public val tag_id: ByteArray,
  public val source: String,
  public val review: String,
  public val created_at: Long,
)

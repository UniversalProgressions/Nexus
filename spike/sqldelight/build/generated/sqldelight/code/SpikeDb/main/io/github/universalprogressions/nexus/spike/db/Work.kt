@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.Long
import kotlin.String

public data class Work(
  public val id: ByteArray,
  public val title: String,
  public val work_kind: String,
  public val created_at: Long,
)

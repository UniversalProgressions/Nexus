@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.Long

public data class Work_edge(
  public val parent_id: ByteArray,
  public val child_id: ByteArray,
  public val position_hint: Long,
)

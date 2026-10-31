@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.String

public data class Work_asset(
  public val work_id: ByteArray,
  public val asset_id: ByteArray,
  public val role: String,
)

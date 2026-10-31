@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.String

public data class SelectAssetsExcludingTag(
  public val asset_id: ByteArray,
  public val primary_path: String?,
)

@file:Suppress("REDUNDANT_VISIBILITY_MODIFIER", "ASSIGNED_VALUE_IS_NEVER_READ")

package io.github.universalprogressions.nexus.spike.db

import kotlin.ByteArray
import kotlin.Long
import kotlin.String

public data class Collection_member(
  public val collection_id: ByteArray,
  public val member_kind: String,
  public val member_id: ByteArray,
  public val added_at: Long,
)

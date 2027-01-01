package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.UserWorkEdge
import io.github.universalprogressions.nexus.model.WorkUserNote
import io.github.universalprogressions.nexus.sqlite.NexusDb

/** Work 的用户备注/标题覆盖和用户定义的 Work parent/child 边。 */
class UserLayerRepository(private val db: NexusDb) {

    private val queries get() = db.userDataQueries

    fun workNoteOf(workId: Id): WorkUserNote? =
        queries.selectWorkUserRow(workId.toBytes()).executeAsOneOrNull()?.let {
            WorkUserNote(
                workId = it.work_id.toId(),
                note = it.note,
                displayTitle = it.display_title,
            )
        }

    fun setWorkNote(workId: Id, note: String, displayTitle: String?) {
        queries.upsertWorkUser(workId.toBytes(), note, displayTitle)
    }

    fun workEdges(): List<UserWorkEdge> =
        queries.selectWorkUserEdgeRows().executeAsList().map {
            UserWorkEdge(
                parentId = it.parent_id.toId(),
                childId = it.child_id.toId(),
                positionHint = it.position_hint.toInt(),
                createdAt = it.created_at,
            )
        }

    fun workEdgesFrom(parentId: Id): List<UserWorkEdge> =
        queries.selectWorkUserEdgeRowsByParent(parentId.toBytes()).executeAsList().map {
            UserWorkEdge(
                parentId = it.parent_id.toId(),
                childId = it.child_id.toId(),
                positionHint = it.position_hint.toInt(),
                createdAt = it.created_at,
            )
        }

    fun setWorkEdge(
        parentId: Id,
        childId: Id,
        positionHint: Int = 0,
        createdAt: Long = System.currentTimeMillis(),
    ) {
        queries.insertWorkUserEdge(
            parentId.toBytes(),
            childId.toBytes(),
            positionHint.toLong(),
            createdAt,
        )
    }

    fun removeWorkEdge(parentId: Id, childId: Id) {
        queries.deleteWorkUserEdge(parentId.toBytes(), childId.toBytes())
    }
}

package com.agate.gamebooster.mapping

internal data class MappingDraft(
    val pkg: String, val profileId: String, val nodes: List<MappingNodeConfig>,
    val width: Int, val height: Int
)

/** Accessed on the main thread. Keep failed writes across overlay recreation. */
internal class MappingDrafts {
    private val pending = mutableMapOf<Pair<String, String>, MappingDraft>()

    fun remember(draft: MappingDraft) {
        pending[draft.pkg to draft.profileId] = draft
    }

    fun find(pkg: String, id: String): MappingDraft? = pending[pkg to id]

    fun saved(draft: MappingDraft) {
        if (find(draft.pkg, draft.profileId) === draft) forget(draft.pkg, draft.profileId)
    }

    fun forget(pkg: String, id: String) {
        pending.remove(pkg to id)
    }
}

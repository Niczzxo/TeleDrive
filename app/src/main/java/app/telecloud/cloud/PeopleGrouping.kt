package app.telecloud.cloud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * On-device same-person grouping for People.
 *
 * There is no recognition model bundled with the app and nothing is sent to a
 * server, so each detected face gets a lightweight embedding built here from
 * ML Kit landmarks and contours plus features of the aligned face crop:
 * landmark geometry, contour size ratios, a normalised luminance grid, a
 * gradient orientation histogram and a colour histogram. Faces are clustered
 * by cosine similarity: pairwise links form connected components, then
 * clusters whose centres are close merge, so one person gets one folder
 * instead of a new folder per photo. Safeguards against merging different
 * people are cannot-links, different user-given names, and two faces in the
 * same photo (which are different people, unless they are a duplicate
 * detection of one face). The user corrects mistakes with Merge and
 * Not this person, and those corrections are never overridden.
 *
 * Persistence is one JSON file in app-private storage
 * (filesDir/telecloud_people_grouping.json):
 * {
 *   "version": 1,
 *   "faces": [{"id","photoId","photoKey","cx","cy","w","h","quality",
 *              "embedding" (Base64 of int16 values scaled by 30000)}],
 *   "scannedPhotos": {"<photoId>": "<photoId>:<sizeBytes>:<dateAdded>"},
 *   "names":  [{"faces":[faceId...], "name": "...", "updatedMs": 0}],
 *   "covers": [{"faces":[faceId...], "photoId": 0, "updatedMs": 0}],
 *   "hiddenFaces": [faceId...],
 *   "detachedFaces": [faceId...],
 *   "mustLink": [[faceId...], ...],
 *   "cannotLink": [{"face": faceId, "against": [faceId...]}],
 *   "lastScanned": 0, "lastWithFaces": 0, "lastPeople": 0,
 *   "lastScanMs": 0, "migratedLegacy": false
 * }
 *
 * A face id is stable across rescans of the same photo: it is the MediaStore
 * photo id plus the face centre and width quantised to 1/50 of the image.
 * Every user correction is stored against face ids, never against a cluster
 * position, so rename, merge, hide, cover and Not this person all survive a
 * re-index: merges are must-link sets, Not this person is a cannot-link set
 * plus a detached flag, and names and covers keep a snapshot of the member
 * face ids and are re-attached to the cluster with the largest overlap.
 */

class PeopleFaceRecord(
    val faceId: String,
    val photoId: Long,
    val photoKey: String,
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
    val quality: Float,
    val embedding: FloatArray
)

data class PeopleNameEntry(val faceIds: Set<String>, val name: String, val updatedMs: Long)
data class PeopleCoverEntry(val faceIds: Set<String>, val photoId: Long, val updatedMs: Long)
data class PeopleCannotLink(val faceId: String, val against: Set<String>)

class PeopleDecisions(
    val names: MutableList<PeopleNameEntry> = mutableListOf(),
    val covers: MutableList<PeopleCoverEntry> = mutableListOf(),
    val hiddenFaceIds: MutableSet<String> = mutableSetOf(),
    val detachedFaceIds: MutableSet<String> = mutableSetOf(),
    val mustLinkGroups: MutableList<MutableSet<String>> = mutableListOf(),
    val cannotLinks: MutableList<PeopleCannotLink> = mutableListOf()
)

class PeopleIndexState(
    var faces: List<PeopleFaceRecord> = emptyList(),
    var scannedPhotoKeys: Map<Long, String> = emptyMap(),
    val decisions: PeopleDecisions = PeopleDecisions(),
    var lastScanned: Int = 0,
    var lastWithFaces: Int = 0,
    var lastPeople: Int = 0,
    var lastScanMs: Long = 0L,
    var migratedLegacy: Boolean = false,
    var embeddingVersion: Int = PeopleGrouping.EMBEDDING_VERSION,
    /** Last computed person assignment, persisted for instant display. */
    var cachedPeople: List<PersonGroup> = emptyList()
)

/** One person entry: a cluster of faces, shown as its distinct photos. */
data class PersonGroup(
    val key: String,
    val faceIds: Set<String>,
    val photoIds: List<Long>,
    val name: String?,
    val coverPhotoId: Long?,
    val hidden: Boolean,
    /** True only for the single bucket of faces too unclear to place. */
    val uncertain: Boolean = false
)

object PeopleGrouping {
    /**
     * Pairwise link threshold. The old engine required a face to average
     * 0.78 against every member of a cluster and 0.81 between cluster
     * centres, which this hand-built embedding rarely reaches for the same
     * person in different light or pose, so one face spawned many folders.
     * Links are now pairwise and transitive (connected components), with
     * the safeguards in [cluster] keeping different people apart.
     */
    const val SIMILARITY_THRESHOLD = 0.62f

    /** Clusters whose centres are at least this close are one person. */
    const val CENTROID_MERGE_THRESHOLD = 0.58f

    /** A lone face this close to a person, with a clear margin, joins them. */
    const val UNCERTAIN_ATTACH_THRESHOLD = 0.52f
    const val UNCERTAIN_ATTACH_MARGIN = 0.03f

    /** Below this quality a lone unmatched face is uncertain, not a folder. */
    const val LOW_QUALITY = 0.45f

    const val EMBEDDING_DIM = 312

    /** Stored embedding format. Changing extractEmbedding needs a settings rebuild. */
    const val EMBEDDING_VERSION = 1

    fun cluster(state: PeopleIndexState): List<PersonGroup> {
        val faces = state.faces.distinctBy { it.faceId }
        if (faces.isEmpty()) return emptyList()
        val byId = faces.associateBy { it.faceId }
        val decisions = state.decisions
        val cannot = HashMap<String, MutableSet<String>>()
        for (link in decisions.cannotLinks) {
            cannot.getOrPut(link.faceId) { mutableSetOf() }.addAll(link.against)
            for (other in link.against) {
                cannot.getOrPut(other) { mutableSetOf() }.add(link.faceId)
            }
        }
        fun namedAs(faceIds: Set<String>): String? = nameFor(decisions, faceIds)

        // Union-find over face ids. Every automatic union is checked at
        // component level, so a cannot-link anywhere between two components
        // blocks a transitive merge through a third face.
        val parent = HashMap<String, String>()
        val members = HashMap<String, MutableSet<String>>()
        for (face in faces) {
            parent[face.faceId] = face.faceId
            members[face.faceId] = mutableSetOf(face.faceId)
        }
        fun find(id: String): String {
            var root = id
            while (parent[root] != root) root = parent[root] ?: root
            var current = id
            while (parent[current] != root) {
                val next = parent[current] ?: root
                parent[current] = root
                current = next
            }
            return root
        }
        fun component(id: String): Set<String> = members[find(id)].orEmpty()
        fun union(a: String, b: String): Boolean {
            val rootA = find(a)
            val rootB = find(b)
            if (rootA == rootB) return false
            val (big, small) = if (members[rootA]!!.size >= members[rootB]!!.size) {
                rootA to rootB
            } else {
                rootB to rootA
            }
            parent[small] = big
            members[big]!!.addAll(members[small]!!)
            members.remove(small)
            return true
        }
        fun cannotConflict(a: Set<String>, b: Set<String>): Boolean =
            a.any { id -> cannot[id]?.any { it in b } == true }
        // Two faces in one photo are two people. The only exception is a
        // duplicate detection: near-identical embedding at almost the same
        // spot, which is one face counted once.
        fun samePhotoConflict(a: Set<String>, b: Set<String>): Boolean {
            val photosB = b.mapNotNull { byId[it]?.photoId }.toSet()
            if (a.none { byId[it]?.photoId in photosB }) return false
            for (idA in a) {
                val faceA = byId[idA] ?: continue
                for (idB in b) {
                    val faceB = byId[idB] ?: continue
                    if (faceA.photoId != faceB.photoId) continue
                    val dx = faceA.centerX - faceB.centerX
                    val dy = faceA.centerY - faceB.centerY
                    val duplicateDetection = dx * dx + dy * dy < 0.0064f &&
                        cosine(faceA.embedding, faceB.embedding) >= 0.85f
                    if (!duplicateDetection) return true
                }
            }
            return false
        }
        fun autoMergeAllowed(a: Set<String>, b: Set<String>): Boolean {
            if (cannotConflict(a, b)) return false
            if (samePhotoConflict(a, b)) return false
            val nameA = namedAs(a)
            val nameB = namedAs(b)
            return nameA == null || nameB == null || nameA == nameB
        }
        fun centroidOf(ids: Set<String>): FloatArray? =
            centroid(ids.mapNotNull { byId[it]?.embedding })

        // 1. The user's own merges first. Only a cannot-link (a later
        // Not this person) can stop one, never similarity.
        for (group in decisions.mustLinkGroups) {
            val present = group.filter { it in byId }
            for (i in 1 until present.size) {
                if (!cannotConflict(component(present[0]), component(present[i]))) {
                    union(present[0], present[i])
                }
            }
        }
        // 2. Folders the user gave the same name are the same person, even
        // when the embeddings are far apart. This dedupes named duplicates.
        val byName = faces.groupBy { namedAs(setOf(it.faceId)) }
        for ((name, namedFaces) in byName) {
            if (name == null || namedFaces.size < 2) continue
            for (i in 1 until namedFaces.size) {
                val a = component(namedFaces[0].faceId)
                val b = component(namedFaces[i].faceId)
                if (a !== b && !cannotConflict(a, b) && !samePhotoConflict(a, b)) {
                    union(namedFaces[0].faceId, namedFaces[i].faceId)
                }
            }
        }
        // 3. Transitive pairwise linking, strongest pairs first. A weak
        // link between two larger clusters also needs their centres to be
        // reasonably close, so one bridge face cannot chain two different
        // people together.
        val edges = mutableListOf<Triple<Float, String, String>>()
        for (i in faces.indices) {
            for (j in i + 1 until faces.size) {
                val score = cosine(faces[i].embedding, faces[j].embedding)
                if (score >= SIMILARITY_THRESHOLD) {
                    edges.add(Triple(score, faces[i].faceId, faces[j].faceId))
                }
            }
        }
        edges.sortByDescending { it.first }
        for ((score, idA, idB) in edges) {
            if (find(idA) == find(idB)) continue
            val a = component(idA)
            val b = component(idB)
            if (!autoMergeAllowed(a, b)) continue
            if (score < 0.70f && a.size + b.size > 2) {
                val centreA = centroidOf(a)
                val centreB = centroidOf(b)
                val centreScore = if (centreA != null && centreB != null) {
                    cosine(centreA, centreB)
                } else {
                    0f
                }
                if (centreScore < UNCERTAIN_ATTACH_THRESHOLD) continue
            }
            union(idA, idB)
        }
        // 4. Centroid merge: duplicate folders of one person (split by
        // light or pose) have close centres even when no single pair is
        // strong. Repeat until nothing merges, best pair first.
        while (true) {
            val roots = members.keys.toList()
            val centres = roots.associateWith { centroidOf(members[it].orEmpty()) }
            var bestPair: Pair<String, String>? = null
            var bestScore = CENTROID_MERGE_THRESHOLD
            for (i in roots.indices) {
                for (j in i + 1 until roots.size) {
                    val a = members[roots[i]].orEmpty()
                    val b = members[roots[j]].orEmpty()
                    if (!autoMergeAllowed(a, b)) continue
                    val centreA = centres[roots[i]] ?: continue
                    val centreB = centres[roots[j]] ?: continue
                    val score = cosine(centreA, centreB)
                    if (score >= bestScore) {
                        bestScore = score
                        bestPair = roots[i] to roots[j]
                    }
                }
            }
            val pair = bestPair ?: break
            if (!union(pair.first, pair.second)) break
        }
        // 5. A lone face reasonably close to one person joins that person
        // instead of becoming another one-photo folder. It needs a clear
        // margin over the next person, unless the match is strong.
        val loneFaces = members.values.filter { it.size == 1 }
            .mapNotNull { byId[it.first()] }
            .sortedByDescending { it.quality }
        for (face in loneFaces) {
            if (component(face.faceId).size != 1) continue
            if (namedAs(setOf(face.faceId)) != null) continue
            val scored = members.entries
                .filter { it.value.size >= 2 || namedAs(it.value) != null }
                .filter { autoMergeAllowed(setOf(face.faceId), it.value) }
                .map { entry ->
                    val centre = centroidOf(entry.value)
                    val centreScore = if (centre != null) {
                        cosine(face.embedding, centre)
                    } else {
                        0f
                    }
                    val bestPair = entry.value.mapNotNull { byId[it] }
                        .maxOfOrNull { cosine(face.embedding, it.embedding) } ?: 0f
                    entry.key to (centreScore + bestPair) / 2f
                }
                .sortedByDescending { it.second }
            val best = scored.firstOrNull() ?: continue
            val secondScore = scored.getOrNull(1)?.second ?: 0f
            if (best.second >= UNCERTAIN_ATTACH_THRESHOLD &&
                (best.second - secondScore >= UNCERTAIN_ATTACH_MARGIN ||
                    best.second >= SIMILARITY_THRESHOLD)
            ) {
                union(face.faceId, best.first)
            }
        }

        // 6. What is left: clear lone faces are people seen once and keep
        // their own folder. Unclear lone faces (small or turned away)
        // go in one Uncertain bucket rather
        // than spawning many one-photo folders. A face the user removed
        // with Not this person stays out of sight on its own.
        val uncertainIds = mutableSetOf<String>()
        val groups = mutableListOf<PersonGroup>()
        for (memberIds in members.values.toList()) {
            val memberFaces = memberIds.mapNotNull { byId[it] }
            if (memberFaces.isEmpty()) continue
            if (memberIds.size == 1) {
                val face = memberFaces.first()
                val removed = face.faceId in decisions.detachedFaceIds
                val named = namedAs(memberIds) != null
                if (!removed && !named && face.quality < LOW_QUALITY) {
                    uncertainIds.add(face.faceId)
                    continue
                }
            }
            groups.add(personGroup(state, memberIds, uncertain = false))
        }
        if (uncertainIds.isNotEmpty()) {
            groups.add(personGroup(state, uncertainIds, uncertain = true))
        }
        return groups.sortedWith(
            compareBy<PersonGroup> { it.uncertain }
                .thenByDescending { it.photoIds.size }
                .thenBy { it.name ?: "Unnamed" }
        )
    }

    private fun personGroup(
        state: PeopleIndexState,
        memberIds: Set<String>,
        uncertain: Boolean
    ): PersonGroup {
        val decisions = state.decisions
        val byId = state.faces.associateBy { it.faceId }
        val members = memberIds.mapNotNull { byId[it] }
        val anchor = members.maxByOrNull { it.quality } ?: members.first()
        val photoIds = members.map { it.photoId }.distinct()
        val cover = coverFor(decisions, memberIds)
            ?.takeIf { it in photoIds } ?: anchor.photoId
        // Hidden survives dedupe and new photos: a person stays hidden
        // while most of their faces are hidden, but one hidden duplicate
        // folder merged into a visible person does not hide that person.
        val hiddenCount = memberIds.count { it in decisions.hiddenFaceIds }
        val hidden = hiddenCount > 0 && hiddenCount * 2 >= memberIds.size ||
            (memberIds.size == 1 && memberIds.first() in decisions.detachedFaceIds)
        return PersonGroup(
            key = if (uncertain) "uncertain" else anchor.faceId,
            faceIds = memberIds.toSet(),
            photoIds = photoIds,
            name = if (uncertain) null else nameFor(decisions, memberIds),
            coverPhotoId = cover,
            hidden = hidden,
            uncertain = uncertain
        )
    }

    fun rename(state: PeopleIndexState, group: PersonGroup, name: String) {
        val decisions = state.decisions
        decisions.names.removeAll { overlap(it.faceIds, group.faceIds) > 0 }
        decisions.names.add(
            PeopleNameEntry(group.faceIds, name.trim(), System.currentTimeMillis())
        )
    }

    fun chooseCover(state: PeopleIndexState, group: PersonGroup, photoId: Long) {
        val decisions = state.decisions
        decisions.covers.removeAll { overlap(it.faceIds, group.faceIds) > 0 }
        decisions.covers.add(
            PeopleCoverEntry(group.faceIds, photoId, System.currentTimeMillis())
        )
    }

    fun merge(state: PeopleIndexState, target: PersonGroup, others: List<PersonGroup>) {
        val decisions = state.decisions
        val union = (target.faceIds + others.flatMap { it.faceIds }).toMutableSet()
        decisions.mustLinkGroups.removeAll { group -> group.any { it in union } }
        decisions.mustLinkGroups.add(union)
        // The user's merge wins over earlier separations inside the union.
        decisions.cannotLinks.removeAll { link ->
            link.faceId in union && link.against.any { it in union }
        }
        decisions.hiddenFaceIds.removeAll(union)
        decisions.detachedFaceIds.removeAll(union)
        // Keep the target name and cover attached to the whole merged group.
        val keepName = target.name ?: others.firstNotNullOfOrNull { it.name }
        decisions.names.removeAll { overlap(it.faceIds, union) > 0 }
        if (!keepName.isNullOrBlank()) {
            decisions.names.add(
                PeopleNameEntry(union.toSet(), keepName, System.currentTimeMillis())
            )
        }
        val keepCover = target.coverPhotoId
        decisions.covers.removeAll { overlap(it.faceIds, union) > 0 }
        if (keepCover != null) {
            decisions.covers.add(
                PeopleCoverEntry(union.toSet(), keepCover, System.currentTimeMillis())
            )
        }
    }

    fun hide(state: PeopleIndexState, group: PersonGroup) {
        state.decisions.hiddenFaceIds.addAll(group.faceIds)
    }

    /** Remove one photo's face(s) from this person, for good. */
    fun notThisPerson(state: PeopleIndexState, group: PersonGroup, photoId: Long) {
        val decisions = state.decisions
        val removedFaces = state.faces
            .filter { it.photoId == photoId && it.faceId in group.faceIds }
            .map { it.faceId }
        if (removedFaces.isEmpty()) return
        val remaining = group.faceIds - removedFaces.toSet()
        for (faceId in removedFaces) {
            decisions.detachedFaceIds.add(faceId)
            if (remaining.isNotEmpty()) {
                decisions.cannotLinks.removeAll { it.faceId == faceId }
                decisions.cannotLinks.add(PeopleCannotLink(faceId, remaining))
            }
            // A face the user removed must not stay must-linked to this group.
            for (mustGroup in decisions.mustLinkGroups) {
                if (mustGroup.any { it in remaining }) mustGroup.remove(faceId)
            }
        }
        decisions.mustLinkGroups.removeAll { it.size < 2 }
        if (group.coverPhotoId == photoId) {
            decisions.covers.removeAll { overlap(it.faceIds, group.faceIds) > 0 }
        }
    }

    private fun overlap(a: Set<String>, b: Set<String>): Int = a.count { it in b }

    private fun nameFor(decisions: PeopleDecisions, faceIds: Set<String>): String? =
        decisions.names
            .filter { overlap(it.faceIds, faceIds) > 0 }
            .maxWithOrNull(
                compareBy<PeopleNameEntry> { overlap(it.faceIds, faceIds) }
                    .thenBy { it.updatedMs }
            )?.name?.takeIf { it.isNotBlank() }

    private fun coverFor(decisions: PeopleDecisions, faceIds: Set<String>): Long? =
        decisions.covers
            .filter { overlap(it.faceIds, faceIds) > 0 }
            .maxWithOrNull(
                compareBy<PeopleCoverEntry> { overlap(it.faceIds, faceIds) }
                    .thenBy { it.updatedMs }
            )?.photoId

    internal fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f
        var normA = 0f
        var normB = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            normA += a[i] * a[i]
            normB += b[i] * b[i]
        }
        if (normA <= 0f || normB <= 0f) return 0f
        return dot / (sqrt(normA) * sqrt(normB))
    }

    private fun centroid(embeddings: List<FloatArray>): FloatArray? {
        val valid = embeddings.filter { it.size == EMBEDDING_DIM }
        if (valid.isEmpty()) return null
        val centre = FloatArray(EMBEDDING_DIM)
        for (embedding in valid) {
            for (i in centre.indices) centre[i] += embedding[i] / valid.size
        }
        return centre
    }
}

class PeopleGroupingStore(context: Context) {
    private val file = File(context.filesDir, "telecloud_people_grouping.json")

    fun load(): PeopleIndexState {
        return try {
            if (!file.isFile) return PeopleIndexState()
            val root = JSONObject(file.readText())
            val decisions = PeopleDecisions()
            val faces = mutableListOf<PeopleFaceRecord>()
            val faceArray = root.optJSONArray("faces") ?: JSONArray()
            for (i in 0 until faceArray.length()) {
                val obj = faceArray.optJSONObject(i) ?: continue
                val embedding = decodeEmbedding(obj.optString("embedding"))
                    ?: continue
                faces.add(
                    PeopleFaceRecord(
                        faceId = obj.optString("id"),
                        photoId = obj.optLong("photoId"),
                        photoKey = obj.optString("photoKey"),
                        centerX = obj.optDouble("cx").toFloat(),
                        centerY = obj.optDouble("cy").toFloat(),
                        width = obj.optDouble("w").toFloat(),
                        height = obj.optDouble("h").toFloat(),
                        quality = obj.optDouble("quality").toFloat(),
                        embedding = embedding
                    )
                )
            }
            val scanned = mutableMapOf<Long, String>()
            val scannedObj = root.optJSONObject("scannedPhotos") ?: JSONObject()
            for (key in scannedObj.keys()) {
                key.toLongOrNull()?.let { scanned[it] = scannedObj.optString(key) }
            }
            val nameArray = root.optJSONArray("names") ?: JSONArray()
            for (i in 0 until nameArray.length()) {
                val obj = nameArray.optJSONObject(i) ?: continue
                decisions.names.add(
                    PeopleNameEntry(
                        readFaceIds(obj.optJSONArray("faces")),
                        obj.optString("name"),
                        obj.optLong("updatedMs")
                    )
                )
            }
            val coverArray = root.optJSONArray("covers") ?: JSONArray()
            for (i in 0 until coverArray.length()) {
                val obj = coverArray.optJSONObject(i) ?: continue
                decisions.covers.add(
                    PeopleCoverEntry(
                        readFaceIds(obj.optJSONArray("faces")),
                        obj.optLong("photoId"),
                        obj.optLong("updatedMs")
                    )
                )
            }
            decisions.hiddenFaceIds.addAll(readFaceIds(root.optJSONArray("hiddenFaces")))
            decisions.detachedFaceIds.addAll(readFaceIds(root.optJSONArray("detachedFaces")))
            val mustArray = root.optJSONArray("mustLink") ?: JSONArray()
            for (i in 0 until mustArray.length()) {
                val group = readFaceIds(mustArray.optJSONArray(i)).toMutableSet()
                if (group.size >= 2) decisions.mustLinkGroups.add(group)
            }
            val cannotArray = root.optJSONArray("cannotLink") ?: JSONArray()
            for (i in 0 until cannotArray.length()) {
                val obj = cannotArray.optJSONObject(i) ?: continue
                decisions.cannotLinks.add(
                    PeopleCannotLink(
                        obj.optString("face"),
                        readFaceIds(obj.optJSONArray("against"))
                    )
                )
            }
            val cachedPeople = mutableListOf<PersonGroup>()
            val peopleArray = root.optJSONArray("people") ?: JSONArray()
            for (i in 0 until peopleArray.length()) {
                val obj = peopleArray.optJSONObject(i) ?: continue
                val photoArray = obj.optJSONArray("photoIds") ?: JSONArray()
                cachedPeople.add(
                    PersonGroup(
                        key = obj.optString("key"),
                        faceIds = readFaceIds(obj.optJSONArray("faceIds")),
                        photoIds = (0 until photoArray.length())
                            .map { photoArray.optLong(it) },
                        name = obj.optString("name").takeIf { it.isNotBlank() },
                        coverPhotoId = obj.optLong("coverPhotoId", -1L)
                            .takeIf { it >= 0L },
                        hidden = obj.optBoolean("hidden", false),
                        uncertain = obj.optBoolean("uncertain", false)
                    )
                )
            }
            PeopleIndexState(
                faces = faces,
                scannedPhotoKeys = scanned,
                decisions = decisions,
                lastScanned = root.optInt("lastScanned"),
                lastWithFaces = root.optInt("lastWithFaces"),
                lastPeople = root.optInt("lastPeople"),
                lastScanMs = root.optLong("lastScanMs"),
                migratedLegacy = root.optBoolean("migratedLegacy", false),
                embeddingVersion = root.optInt("version", 1),
                cachedPeople = cachedPeople
            )
        } catch (_: Exception) {
            PeopleIndexState()
        }
    }

    fun save(state: PeopleIndexState) {
        try {
            val root = JSONObject()
            root.put("version", state.embeddingVersion)
            val faceArray = JSONArray()
            for (face in state.faces) {
                faceArray.put(
                    JSONObject()
                        .put("id", face.faceId)
                        .put("photoId", face.photoId)
                        .put("photoKey", face.photoKey)
                        .put("cx", face.centerX.toDouble())
                        .put("cy", face.centerY.toDouble())
                        .put("w", face.width.toDouble())
                        .put("h", face.height.toDouble())
                        .put("quality", face.quality.toDouble())
                        .put("embedding", encodeEmbedding(face.embedding))
                )
            }
            root.put("faces", faceArray)
            val scannedObj = JSONObject()
            for ((photoId, key) in state.scannedPhotoKeys) {
                scannedObj.put(photoId.toString(), key)
            }
            root.put("scannedPhotos", scannedObj)
            val decisions = state.decisions
            root.put("names", JSONArray().apply {
                for (entry in decisions.names) {
                    put(
                        JSONObject()
                            .put("faces", JSONArray(entry.faceIds.toList()))
                            .put("name", entry.name)
                            .put("updatedMs", entry.updatedMs)
                    )
                }
            })
            root.put("covers", JSONArray().apply {
                for (entry in decisions.covers) {
                    put(
                        JSONObject()
                            .put("faces", JSONArray(entry.faceIds.toList()))
                            .put("photoId", entry.photoId)
                            .put("updatedMs", entry.updatedMs)
                    )
                }
            })
            root.put("hiddenFaces", JSONArray(decisions.hiddenFaceIds.toList()))
            root.put("detachedFaces", JSONArray(decisions.detachedFaceIds.toList()))
            root.put("mustLink", JSONArray().apply {
                for (group in decisions.mustLinkGroups) put(JSONArray(group.toList()))
            })
            root.put("cannotLink", JSONArray().apply {
                for (link in decisions.cannotLinks) {
                    put(
                        JSONObject()
                            .put("face", link.faceId)
                            .put("against", JSONArray(link.against.toList()))
                    )
                }
            })
            val assignment = PeopleGrouping.cluster(state)
            state.cachedPeople = assignment
            root.put("people", JSONArray().apply {
                for (person in assignment) {
                    put(
                        JSONObject()
                            .put("key", person.key)
                            .put("faceIds", JSONArray(person.faceIds.toList()))
                            .put("photoIds", JSONArray(person.photoIds))
                            .put("name", person.name ?: JSONObject.NULL)
                            .put("coverPhotoId", person.coverPhotoId ?: -1L)
                            .put("hidden", person.hidden)
                            .put("uncertain", person.uncertain)
                    )
                }
            })
            root.put("lastScanned", state.lastScanned)
            root.put("lastWithFaces", state.lastWithFaces)
            root.put("lastPeople", state.lastPeople)
            root.put("lastScanMs", state.lastScanMs)
            root.put("migratedLegacy", state.migratedLegacy)
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString())
                tmp.delete()
            }
        } catch (_: Exception) {
            // Grouping still works for this session if storage fails.
        }
    }

    fun clear() {
        try {
            file.delete()
            File(file.parentFile, file.name + ".tmp").delete()
        } catch (_: Exception) {
        }
    }

    private fun readFaceIds(array: JSONArray?): Set<String> {
        if (array == null) return emptySet()
        return (0 until array.length()).mapNotNull { array.optString(it) }
            .filter { it.isNotBlank() }.toSet()
    }

    private fun encodeEmbedding(embedding: FloatArray): String {
        val bytes = ByteArray(embedding.size * 2)
        for (i in embedding.indices) {
            val value = (embedding[i] * 30000f).roundToInt().coerceIn(-32768, 32767)
            bytes[i * 2] = (value shr 8).toByte()
            bytes[i * 2 + 1] = value.toByte()
        }
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun decodeEmbedding(encoded: String): FloatArray? {
        if (encoded.isBlank()) return null
        return try {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            if (bytes.size != PeopleGrouping.EMBEDDING_DIM * 2) return null
            FloatArray(PeopleGrouping.EMBEDDING_DIM) { i ->
                val value = (bytes[i * 2].toInt() shl 8) or (bytes[i * 2 + 1].toInt() and 0xFF)
                value / 30000f
            }
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Detect faces in [photos] and rebuild the index. Unchanged photos reuse
 * their stored faces unless [force] is set, so a normal visit only scans new
 * photos. A forced rescan re-detects everything, and because face ids are
 * derived from the photo and face position, stored corrections still apply.
 */
suspend fun indexPeoplePhotos(
    context: Context,
    photos: List<MediaItem>,
    previous: PeopleIndexState,
    force: Boolean,
    onProgress: (done: Int, total: Int) -> Unit
): PeopleIndexState {
    val photoKeyOf = { photo: MediaItem -> "${photo.id}:${photo.sizeBytes}:${photo.dateAdded}" }
    // One scan is enough: unchanged photos (same id, size and date)
    // reuse their stored faces and are never re-detected. A full rescan
    // happens only when the user asks for it in Face Grouping settings.
    val rebuild = force
    val toScan = photos.filter { photo ->
        rebuild || previous.scannedPhotoKeys[photo.id] != photoKeyOf(photo)
    }
    val keptFaces = if (rebuild) {
        emptyList()
    } else {
        val currentIds = photos.map { it.id }.toSet()
        val rescanIds = toScan.map { it.id }.toSet()
        previous.faces.filter { it.photoId in currentIds && it.photoId !in rescanIds }
    }
    val found = keptFaces.toMutableList()
    onProgress(0, toScan.size)
    if (toScan.isNotEmpty()) {
        val detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
                .setMinFaceSize(0.07f)
                .build()
        )
        try {
            var done = 0
            for (photo in toScan) {
                val bitmap = withContext(Dispatchers.IO) {
                    loadThumbnailBitmap(context, photo.uri, 640)
                }
                if (bitmap != null) {
                    val safeBitmap = if (bitmap.config == Bitmap.Config.HARDWARE) {
                        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap
                    } else {
                        bitmap
                    }
                    val faces = runCatching { detectFaces(detector, safeBitmap) }
                        .getOrDefault(emptyList())
                    val records = withContext(Dispatchers.Default) {
                        faces.mapNotNull { face ->
                            faceRecord(photo, photoKeyOf(photo), safeBitmap, face)
                        }
                    }
                    val usedIds = mutableSetOf<String>()
                    for (record in records) {
                        var faceId = record.faceId
                        var suffix = 2
                        while (faceId in usedIds) {
                            faceId = "${record.faceId}_$suffix"
                            suffix++
                        }
                        usedIds.add(faceId)
                        found.add(
                            PeopleFaceRecord(
                                faceId, record.photoId, record.photoKey,
                                record.centerX, record.centerY,
                                record.width, record.height,
                                record.quality, record.embedding
                            )
                        )
                    }
                }
                done++
                onProgress(done, toScan.size)
            }
        } finally {
            runCatching { detector.close() }
        }
    }
    previous.faces = found
    previous.scannedPhotoKeys = photos.associate { it.id to photoKeyOf(it) }
    previous.lastScanned = photos.size
    previous.lastWithFaces = found.map { it.photoId }.distinct().size
    previous.lastScanMs = System.currentTimeMillis()
    previous.embeddingVersion = PeopleGrouping.EMBEDDING_VERSION
    return previous
}

private suspend fun detectFaces(detector: FaceDetector, bitmap: Bitmap): List<Face> =
    suspendCancellableCoroutine { continuation ->
        detector.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { faces ->
                if (continuation.isActive) continuation.resume(faces)
            }
            .addOnFailureListener { error ->
                if (continuation.isActive) continuation.resumeWithException(error)
            }
    }

/**
 * Carry over organisation from the earlier detection-only People screen,
 * which keyed names, merges, covers, hides and removals by photo id. Each
 * photo maps to its best face, so other people in the same photo are not
 * renamed or hidden by mistake.
 */
fun migrateLegacyPeopleDecisions(context: Context, state: PeopleIndexState) {
    if (state.migratedLegacy) return
    val prefs = context.getSharedPreferences("telecloud_people", Context.MODE_PRIVATE)
    fun longMap(key: String): Map<Long, Long> = try {
        val obj = JSONObject(prefs.getString(key, "{}") ?: "{}")
        obj.keys().asSequence().mapNotNull { k ->
            k.toLongOrNull()?.let { it to obj.optLong(k) }
        }.toMap()
    } catch (_: Exception) {
        emptyMap()
    }
    fun longSet(key: String): Set<Long> = try {
        val array = JSONArray(prefs.getString(key, "[]") ?: "[]")
        (0 until array.length()).map { array.optLong(it) }.toSet()
    } catch (_: Exception) {
        emptySet()
    }
    val names = try {
        val obj = JSONObject(prefs.getString("people_names", "{}") ?: "{}")
        obj.keys().asSequence().mapNotNull { k ->
            k.toLongOrNull()?.let { it to obj.optString(k) }
        }.toMap()
    } catch (_: Exception) {
        emptyMap()
    }
    val covers = longMap("people_covers")
    val merged = longMap("people_merged")
    val hidden = longSet("people_hidden")
    val removed = longSet("people_removed")
    if (names.isEmpty() && covers.isEmpty() && merged.isEmpty() &&
        hidden.isEmpty() && removed.isEmpty()
    ) {
        state.migratedLegacy = true
        return
    }
    if (state.faces.isEmpty()) return
    val bestFaceByPhoto = state.faces.groupBy { it.photoId }
        .mapValues { (_, faces) -> faces.maxByOrNull { it.quality }?.faceId }
    val decisions = state.decisions
    val now = System.currentTimeMillis()
    for ((photoId, name) in names) {
        val faceId = bestFaceByPhoto[photoId] ?: continue
        if (name.isNotBlank()) {
            decisions.names.add(PeopleNameEntry(setOf(faceId), name, now))
        }
    }
    for ((photoId, coverPhotoId) in covers) {
        val faceId = bestFaceByPhoto[photoId] ?: continue
        decisions.covers.add(PeopleCoverEntry(setOf(faceId), coverPhotoId, now))
    }
    for ((sourcePhotoId, targetPhotoId) in merged) {
        val source = bestFaceByPhoto[sourcePhotoId] ?: continue
        val target = bestFaceByPhoto[targetPhotoId] ?: continue
        if (source != target) {
            decisions.mustLinkGroups.add(mutableSetOf(source, target))
        }
    }
    for (photoId in hidden) {
        bestFaceByPhoto[photoId]?.let { decisions.hiddenFaceIds.add(it) }
    }
    for (photoId in removed) {
        bestFaceByPhoto[photoId]?.let { decisions.detachedFaceIds.add(it) }
    }
    state.migratedLegacy = true
}

private fun faceRecord(
    photo: MediaItem,
    photoKey: String,
    bitmap: Bitmap,
    face: Face
): PeopleFaceRecord? {
    val box = face.boundingBox
    if (box.width() < 18 || box.height() < 18) return null
    val centerX = box.exactCenterX() / bitmap.width
    val centerY = box.exactCenterY() / bitmap.height
    val width = box.width().toFloat() / bitmap.width
    val height = box.height().toFloat() / bitmap.height
    val faceId = "f${photo.id}_${(centerX * 50).roundToInt()}" +
        "_${(centerY * 50).roundToInt()}_${(width * 50).roundToInt()}"
    val embedding = extractEmbedding(bitmap, face) ?: return null
    val posePenalty = (abs(face.headEulerAngleY) / 45f).coerceIn(0f, 1f) * 0.35f +
        (abs(face.headEulerAngleZ) / 40f).coerceIn(0f, 1f) * 0.15f
    val quality = (width.coerceIn(0f, 0.6f) / 0.6f * 0.7f + 0.3f - posePenalty)
        .coerceIn(0.01f, 1f)
    return PeopleFaceRecord(
        faceId, photo.id, photoKey, centerX, centerY, width, height,
        quality, embedding
    )
}

/**
 * Lightweight embedding, 312 dimensions:
 * 20 landmark geometry, 8 contour ratios, 144 luminance grid,
 * 128 gradient histogram, 12 colour histogram. Blocks are centred and
 * weighted so cosine similarity is meaningful without a learned model.
 */
private fun extractEmbedding(bitmap: Bitmap, face: Face): FloatArray? {
    val box = face.boundingBox
    fun landmark(type: Int): PointF? = face.getLandmark(type)?.position
    val rawEyes = listOfNotNull(
        landmark(FaceLandmark.LEFT_EYE), landmark(FaceLandmark.RIGHT_EYE)
    ).sortedBy { it.x }
    val eyeA: PointF
    val eyeB: PointF
    if (rawEyes.size == 2) {
        eyeA = rawEyes[0]
        eyeB = rawEyes[1]
    } else {
        eyeA = PointF(box.left + box.width() * 0.32f, box.top + box.height() * 0.40f)
        eyeB = PointF(box.left + box.width() * 0.68f, box.top + box.height() * 0.40f)
    }
    val eyeMid = PointF((eyeA.x + eyeB.x) / 2f, (eyeA.y + eyeB.y) / 2f)
    val interocular = hypot(eyeB.x - eyeA.x, eyeB.y - eyeA.y)
    if (interocular < 10f) return null
    val angle = atan2(eyeB.y - eyeA.y, eyeB.x - eyeA.x)
    val cosA = cos(angle)
    val sinA = sin(angle)
    // Point in eye-centred units: eyes land at (-0.5, 0) and (0.5, 0).
    fun normalise(point: PointF): FloatArray {
        val dx = (point.x - eyeMid.x) / interocular
        val dy = (point.y - eyeMid.y) / interocular
        return floatArrayOf(dx * cosA + dy * sinA, -dx * sinA + dy * cosA)
    }
    fun sortedPair(first: Int, second: Int): Pair<PointF?, PointF?> {
        val points = listOfNotNull(landmark(first), landmark(second)).sortedBy { it.x }
        return when (points.size) {
            2 -> points[0] to points[1]
            1 -> points[0] to null
            else -> null to null
        }
    }
    val (mouthA, mouthB) = sortedPair(FaceLandmark.MOUTH_LEFT, FaceLandmark.MOUTH_RIGHT)
    val (cheekA, cheekB) = sortedPair(FaceLandmark.LEFT_CHEEK, FaceLandmark.RIGHT_CHEEK)
    val (earA, earB) = sortedPair(FaceLandmark.LEFT_EAR, FaceLandmark.RIGHT_EAR)
    val geometryPoints: List<Pair<PointF?, FloatArray>> = listOf(
        eyeA to floatArrayOf(-0.5f, 0f),
        eyeB to floatArrayOf(0.5f, 0f),
        landmark(FaceLandmark.NOSE_BASE) to floatArrayOf(0f, 0.55f),
        mouthA to floatArrayOf(-0.35f, 1.0f),
        mouthB to floatArrayOf(0.35f, 1.0f),
        landmark(FaceLandmark.MOUTH_BOTTOM) to floatArrayOf(0f, 1.15f),
        cheekA to floatArrayOf(-0.85f, 0.55f),
        cheekB to floatArrayOf(0.85f, 0.55f),
        earA to floatArrayOf(-1.0f, 0.3f),
        earB to floatArrayOf(1.0f, 0.3f)
    )
    val geometry = FloatArray(20)
    geometryPoints.forEachIndexed { index, (point, typical) ->
        if (point != null) {
            val normalised = normalise(point)
            geometry[index * 2] = ((normalised[0] - typical[0]) * 2.5f).coerceIn(-1f, 1f)
            geometry[index * 2 + 1] = ((normalised[1] - typical[1]) * 2.5f).coerceIn(-1f, 1f)
        }
    }

    fun contourSize(type: Int): FloatArray? {
        val points = face.getContour(type)?.points ?: return null
        if (points.isEmpty()) return null
        val normalised = points.map { normalise(it) }
        val xs = normalised.map { it[0] }
        val ys = normalised.map { it[1] }
        return floatArrayOf(
            (xs.maxOrNull() ?: 0f) - (xs.minOrNull() ?: 0f),
            (ys.maxOrNull() ?: 0f) - (ys.minOrNull() ?: 0f)
        )
    }
    fun ratio(value: Float?, typical: Float): Float =
        if (value == null) 0f else ((value - typical) * 1.5f).coerceIn(-1f, 1f)
    val faceContour = contourSize(FaceContour.FACE)
    val eyeContourA = contourSize(FaceContour.LEFT_EYE)
    val eyeContourB = contourSize(FaceContour.RIGHT_EYE)
    val browContour = contourSize(FaceContour.LEFT_EYEBROW_TOP)
    val noseContour = contourSize(FaceContour.NOSE_BOTTOM)
    val lipContour = contourSize(FaceContour.UPPER_LIP_TOP)
    val ratios = floatArrayOf(
        ratio(faceContour?.get(0) ?: (box.width() / interocular), 2.0f),
        ratio(faceContour?.get(1) ?: (box.height() / interocular), 2.6f),
        ratio(listOfNotNull(eyeContourA?.get(0), eyeContourB?.get(0)).averageOrNull(), 0.55f),
        ratio(listOfNotNull(eyeContourA?.get(1), eyeContourB?.get(1)).averageOrNull(), 0.18f),
        ratio(browContour?.get(0), 0.65f),
        ratio(noseContour?.get(0), 0.45f),
        ratio(lipContour?.get(0), 0.75f),
        ratio(lipContour?.get(1), 0.28f)
    )

    // Aligned crop sampling. u and v are eye-centred units as above.
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    fun samplePixel(u: Float, v: Float): Int {
        val x = eyeMid.x + (u * cosA - v * sinA) * interocular
        val y = eyeMid.y + (u * sinA + v * cosA) * interocular
        val ix = x.roundToInt().coerceIn(0, bitmap.width - 1)
        val iy = y.roundToInt().coerceIn(0, bitmap.height - 1)
        return pixels[iy * bitmap.width + ix]
    }
    fun grayOf(pixel: Int): Float =
        (0.299f * Color.red(pixel) + 0.587f * Color.green(pixel) +
            0.114f * Color.blue(pixel)) / 255f
    fun insideFace(u: Float, v: Float): Boolean {
        val du = u / 1.02f
        val dv = (v - 0.4f) / 1.32f
        return du * du + dv * dv <= 1f
    }

    val luminance = FloatArray(144)
    val lumValues = mutableListOf<Float>()
    val lumInside = BooleanArray(144)
    for (row in 0 until 12) {
        for (col in 0 until 12) {
            val u = -1.05f + col * (2.1f / 11f)
            val v = -0.85f + row * (2.5f / 11f)
            val index = row * 12 + col
            if (insideFace(u, v)) {
                lumInside[index] = true
                val value = grayOf(samplePixel(u, v))
                luminance[index] = value
                lumValues.add(value)
            }
        }
    }
    if (lumValues.isNotEmpty()) {
        val mean = lumValues.average().toFloat()
        val variance = lumValues.map { (it - mean) * (it - mean) }.average().toFloat()
        val deviation = sqrt(variance).coerceAtLeast(0.05f)
        for (i in luminance.indices) {
            luminance[i] = if (lumInside[i]) {
                ((luminance[i] - mean) / deviation).coerceIn(-2f, 2f) / 2f
            } else {
                0f
            }
        }
    }

    // Gradient orientation histogram over the aligned crop, 4 by 4 cells.
    val cropSize = 48
    val crop = FloatArray(cropSize * cropSize)
    for (row in 0 until cropSize) {
        for (col in 0 until cropSize) {
            val u = -1.1f + col * (2.2f / (cropSize - 1))
            val v = -0.9f + row * (2.6f / (cropSize - 1))
            crop[row * cropSize + col] =
                if (insideFace(u, v)) grayOf(samplePixel(u, v)) else 0.5f
        }
    }
    val hog = FloatArray(128)
    for (row in 1 until cropSize - 1) {
        for (col in 1 until cropSize - 1) {
            val gx = crop[row * cropSize + col + 1] - crop[row * cropSize + col - 1]
            val gy = crop[(row + 1) * cropSize + col] - crop[(row - 1) * cropSize + col]
            val magnitude = hypot(gx, gy)
            if (magnitude < 0.01f) continue
            var orientation = atan2(gy, gx)
            if (orientation < 0f) orientation += Math.PI.toFloat()
            val bin = (orientation / Math.PI.toFloat() * 8f).toInt().coerceIn(0, 7)
            val cell = (row / 12) * 4 + (col / 12)
            hog[cell * 8 + bin] += magnitude
        }
    }
    for (cell in 0 until 16) {
        var norm = 0f
        for (bin in 0 until 8) norm += hog[cell * 8 + bin] * hog[cell * 8 + bin]
        norm = sqrt(norm)
        for (bin in 0 until 8) {
            hog[cell * 8 + bin] =
                (if (norm > 0f) hog[cell * 8 + bin] / norm else 0f) - 0.18f
        }
    }

    // Colour histogram of the face area: hue weighted by saturation, plus value.
    val colour = FloatArray(12)
    val hsv = FloatArray(3)
    var colourSamples = 0
    for (row in 0 until 24) {
        for (col in 0 until 24) {
            val u = -1.05f + col * (2.1f / 23f)
            val v = -0.85f + row * (2.5f / 23f)
            if (!insideFace(u, v)) continue
            Color.colorToHSV(samplePixel(u, v), hsv)
            val hueBin = (hsv[0] / 45f).toInt().coerceIn(0, 7)
            colour[hueBin] += hsv[1]
            val valueBin = (hsv[2] * 4f).toInt().coerceIn(0, 3)
            colour[8 + valueBin] += 1f
            colourSamples++
        }
    }
    if (colourSamples > 0) {
        val hueTotal = (0 until 8).sumOf { colour[it].toDouble() }.toFloat()
        for (bin in 0 until 8) {
            colour[bin] = if (hueTotal > 0f) colour[bin] / hueTotal - 0.125f else 0f
        }
        for (bin in 8 until 12) {
            colour[bin] = colour[bin] / colourSamples - 0.25f
        }
    }

    val embedding = FloatArray(PeopleGrouping.EMBEDDING_DIM)
    var offset = 0
    fun addBlock(block: FloatArray, weight: Float, normaliseBlock: Boolean) {
        var norm = 1f
        if (normaliseBlock) {
            var sum = 0f
            for (value in block) sum += value * value
            norm = sqrt(sum).coerceAtLeast(0.0001f)
        }
        for (value in block) {
            embedding[offset] = value / norm * weight
            offset++
        }
    }
    addBlock(geometry, 0.9f, normaliseBlock = false)
    addBlock(ratios, 0.7f, normaliseBlock = false)
    addBlock(luminance, 1.15f, normaliseBlock = true)
    addBlock(hog, 1.0f, normaliseBlock = true)
    addBlock(colour, 0.45f, normaliseBlock = true)
    var total = 0f
    for (value in embedding) total += value * value
    total = sqrt(total)
    if (total <= 0f) return null
    for (i in embedding.indices) embedding[i] /= total
    return embedding
}

private fun List<Float>.averageOrNull(): Float? =
    if (isEmpty()) null else average().toFloat()

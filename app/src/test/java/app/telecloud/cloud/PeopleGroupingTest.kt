package app.telecloud.cloud

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Synthetic-embedding tests for one-folder-per-person clustering.
 * Embeddings are built in a few dimensions of the real 312-dim space, so
 * cosine similarities are exact and known: two unit vectors at angles
 * a and b in the same plane have similarity cos(a - b).
 */
class PeopleGroupingTest {

    private fun embedding(vararg parts: Pair<Int, Float>): FloatArray {
        val vector = FloatArray(PeopleGrouping.EMBEDDING_DIM)
        for ((index, value) in parts) vector[index] = value
        var norm = 0f
        for (value in vector) norm += value * value
        norm = sqrt(norm)
        if (norm > 0f) for (i in vector.indices) vector[i] /= norm
        return vector
    }

    /** Unit vector at [degrees] in the plane spanned by dims [a] and [b]. */
    private fun at(degrees: Double, a: Int = 0, b: Int = 1): FloatArray {
        val radians = Math.toRadians(degrees)
        return embedding(a to cos(radians).toFloat(), b to sin(radians).toFloat())
    }

    private fun face(
        id: String,
        photoId: Long,
        embedding: FloatArray,
        quality: Float = 0.9f,
        centerX: Float = 0.5f,
        centerY: Float = 0.5f
    ) = PeopleFaceRecord(
        faceId = id,
        photoId = photoId,
        photoKey = "$photoId:1:1",
        centerX = centerX,
        centerY = centerY,
        width = 0.3f,
        height = 0.3f,
        quality = quality,
        embedding = embedding
    )

    private fun stateOf(
        faces: List<PeopleFaceRecord>,
        decisions: PeopleDecisions = PeopleDecisions()
    ) = PeopleIndexState(faces = faces, decisions = decisions)

    private fun groupOf(groups: List<PersonGroup>, faceId: String): PersonGroup =
        groups.first { faceId in it.faceIds }

    @Test
    fun samePersonVariantsMergeIntoOneFolder() {
        // One person in varied light and pose: neighbours are similar,
        // the extremes are not, but transitive linking joins them all.
        val mine = listOf(
            face("a", 1, at(0.0)),
            face("b", 2, at(35.0)),
            face("c", 3, at(70.0)),
            face("d", 4, at(20.0))
        )
        // A different person, far away in embedding space.
        val other = listOf(
            face("e", 5, at(0.0, 2, 3)),
            face("f", 6, at(25.0, 2, 3))
        )
        val groups = PeopleGrouping.cluster(stateOf(mine + other))
        assertEquals(2, groups.size)
        assertEquals(setOf("a", "b", "c", "d"), groupOf(groups, "a").faceIds)
        assertEquals(listOf(1L, 2L, 3L, 4L), groupOf(groups, "a").photoIds.sorted())
        assertEquals(setOf("e", "f"), groupOf(groups, "e").faceIds)
    }

    @Test
    fun duplicateFoldersMergeByCentroidOnReindex() {
        // Two folders of one person split by lighting. No cross pair is
        // strong (about 0.54), but the folder centres are close (cos 50).
        fun variant(prototypeDegrees: Double, noiseDim: Int, noise: Float): FloatArray {
            val radians = Math.toRadians(prototypeDegrees)
            return embedding(
                0 to cos(radians).toFloat(),
                1 to sin(radians).toFloat(),
                noiseDim to noise
            )
        }
        val faces = listOf(
            face("a", 1, variant(0.0, 2, 0.45f)),
            face("b", 2, variant(0.0, 2, -0.45f)),
            face("c", 3, variant(50.0, 3, 0.45f)),
            face("d", 4, variant(50.0, 3, -0.45f))
        )
        val groups = PeopleGrouping.cluster(stateOf(faces))
        assertEquals(1, groups.size)
        assertEquals(4, groups[0].photoIds.size)
    }

    @Test
    fun loneFaceCloseToAPersonJoinsThemInsteadOfNewFolder() {
        // Similarity about 0.54: below the pair threshold, close enough
        // to attach to the one clear person.
        val faces = listOf(
            face("a", 1, at(0.0)),
            face("b", 2, at(10.0)),
            face("c", 3, at(65.0))
        )
        val groups = PeopleGrouping.cluster(stateOf(faces))
        assertEquals(1, groups.size)
        assertEquals(3, groups[0].photoIds.size)
    }

    @Test
    fun cannotLinkBlocksTransitiveMerge() {
        // a-b and b-c are both strong links, but the user removed c from
        // this person, so c must stay out even through b.
        val faces = listOf(
            face("a", 1, at(0.0)),
            face("b", 2, at(30.0)),
            face("c", 3, at(60.0))
        )
        val decisions = PeopleDecisions(
            cannotLinks = mutableListOf(PeopleCannotLink("c", setOf("a", "b"))),
            detachedFaceIds = mutableSetOf("c")
        )
        val groups = PeopleGrouping.cluster(stateOf(faces, decisions))
        assertEquals(setOf("a", "b"), groupOf(groups, "a").faceIds)
        assertEquals(setOf("c"), groupOf(groups, "c").faceIds)
        assertTrue(groupOf(groups, "c").hidden)
    }

    @Test
    fun userMergeNameAndCoverSurviveClustering() {
        val faces = listOf(
            face("a", 1, at(0.0)),
            face("b", 2, at(0.0, 2, 3))
        )
        val decisions = PeopleDecisions(
            mustLinkGroups = mutableListOf(mutableSetOf("a", "b")),
            names = mutableListOf(PeopleNameEntry(setOf("a", "b"), "Rafsan", 1L)),
            covers = mutableListOf(PeopleCoverEntry(setOf("a", "b"), 2L, 1L))
        )
        val groups = PeopleGrouping.cluster(stateOf(faces, decisions))
        assertEquals(1, groups.size)
        assertEquals("Rafsan", groups[0].name)
        assertEquals(2L, groups[0].coverPhotoId)
        assertEquals(2, groups[0].photoIds.size)
    }

    @Test
    fun sameNameFoldersMergeAndDifferentNamesNeverAutoMerge() {
        val sameName = listOf(
            face("a", 1, at(0.0)),
            face("b", 2, at(0.0, 2, 3))
        )
        val sameNameDecisions = PeopleDecisions(
            names = mutableListOf(
                PeopleNameEntry(setOf("a"), "Rafsan", 1L),
                PeopleNameEntry(setOf("b"), "Rafsan", 2L)
            )
        )
        val merged = PeopleGrouping.cluster(stateOf(sameName, sameNameDecisions))
        assertEquals(1, merged.size)
        assertEquals("Rafsan", merged[0].name)

        // Near-identical embeddings, but the user named them differently.
        val differentNames = listOf(
            face("a", 1, at(0.0)),
            face("b", 2, at(5.0))
        )
        val differentDecisions = PeopleDecisions(
            names = mutableListOf(
                PeopleNameEntry(setOf("a"), "Rafsan", 1L),
                PeopleNameEntry(setOf("b"), "Omar", 2L)
            )
        )
        val kept = PeopleGrouping.cluster(stateOf(differentNames, differentDecisions))
        assertEquals(2, kept.size)
    }

    @Test
    fun twoFacesInOnePhotoAreDifferentPeople() {
        // a and x appear together in photo 1, so they cannot be one
        // person even though their embeddings are close. Each still
        // groups with their own other photo.
        val faces = listOf(
            face("a", 1, at(0.0), centerX = 0.3f),
            face("x", 1, at(20.0), centerX = 0.7f),
            face("b", 2, at(8.0)),
            face("y", 3, at(28.0))
        )
        val groups = PeopleGrouping.cluster(stateOf(faces))
        assertEquals(2, groups.size)
        assertEquals(setOf("a", "b"), groupOf(groups, "a").faceIds)
        assertEquals(setOf("x", "y"), groupOf(groups, "x").faceIds)
    }

    @Test
    fun duplicateDetectionInOnePhotoCountsPhotoOnce() {
        val faces = listOf(
            face("a", 1, at(0.0), centerX = 0.50f),
            face("a2", 1, at(3.0), centerX = 0.52f),
            face("b", 2, at(10.0))
        )
        val groups = PeopleGrouping.cluster(stateOf(faces))
        assertEquals(1, groups.size)
        assertEquals(listOf(1L, 2L), groups[0].photoIds.sorted())
    }

    @Test
    fun unclearLoneFacesShareOneUncertainBucket() {
        val faces = listOf(
            face("a", 1, at(0.0)),
            face("b", 2, at(10.0)),
            // Small or turned-away faces that match nobody: one bucket,
            // not a folder each.
            face("u1", 3, at(0.0, 2, 3), quality = 0.3f),
            face("u2", 4, at(0.0, 4, 5), quality = 0.35f),
            // A clear face seen once is a person with their own folder.
            face("solo", 5, at(0.0, 6, 7), quality = 0.9f)
        )
        val groups = PeopleGrouping.cluster(stateOf(faces))
        assertEquals(3, groups.size)
        val uncertain = groups.first { it.uncertain }
        assertEquals(setOf("u1", "u2"), uncertain.faceIds)
        assertEquals(2, uncertain.photoIds.size)
        assertFalse(groupOf(groups, "solo").uncertain)
        assertEquals(setOf("solo"), groupOf(groups, "solo").faceIds)
    }

    @Test
    fun hiddenDecisionSurvivesDedupeAndNewPhotos() {
        // A hidden duplicate merged into a visible person must not hide
        // the person; a hidden person with one new photo stays hidden.
        val visible = listOf(
            face("a", 1, at(0.0)),
            face("b", 2, at(10.0)),
            face("c", 3, at(20.0))
        )
        val hiddenDuplicate = PeopleDecisions(hiddenFaceIds = mutableSetOf("c"))
        val merged = PeopleGrouping.cluster(stateOf(visible, hiddenDuplicate))
        assertEquals(1, merged.size)
        assertFalse(merged[0].hidden)

        val hiddenPerson = PeopleDecisions(hiddenFaceIds = mutableSetOf("a", "b"))
        val stillHidden = PeopleGrouping.cluster(stateOf(visible, hiddenPerson))
        assertEquals(1, stillHidden.size)
        assertTrue(stillHidden[0].hidden)
    }
}

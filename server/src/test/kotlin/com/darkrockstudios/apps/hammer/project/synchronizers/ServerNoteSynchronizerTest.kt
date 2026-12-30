package com.darkrockstudios.apps.hammer.project.synchronizers

import com.darkrockstudios.apps.hammer.base.http.ApiProjectEntity
import com.darkrockstudios.apps.hammer.base.http.ClientEntityState
import com.darkrockstudios.apps.hammer.base.http.EntityHash
import com.darkrockstudios.apps.hammer.base.http.synchronizer.EntityConflictException
import com.darkrockstudios.apps.hammer.base.http.synchronizer.PropertyBagHasher
import com.darkrockstudios.apps.hammer.base.props.MAX_OWNER_BYTES
import com.darkrockstudios.apps.hammer.base.props.PropertyBag
import com.darkrockstudios.apps.hammer.base.props.PropertyEntry
import com.darkrockstudios.apps.hammer.project.EntityDefinition
import com.darkrockstudios.apps.hammer.project.EntityNotFound
import com.darkrockstudios.apps.hammer.project.EntityTypeConflictException
import com.darkrockstudios.apps.hammer.project.EntityValidationException
import com.darkrockstudios.apps.hammer.project.OwnerId
import com.darkrockstudios.apps.hammer.utilities.SResult
import com.darkrockstudios.apps.hammer.utilities.isSuccess
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.serializer
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

class ServerNoteSynchronizerTest :
	ServerEntitySynchronizerTest<ApiProjectEntity.NoteEntity, ServerNoteSynchronizer>() {

	override val entityType: ApiProjectEntity.Type = ApiProjectEntity.Type.NOTE
	override val entityClazz: KClass<ApiProjectEntity.NoteEntity> =
		ApiProjectEntity.NoteEntity::class
	override val pathStub: String = "note"

	@BeforeEach
	override fun setup() {
		super.setup()
	}

	override fun createSynchronizer(): ServerNoteSynchronizer {
		return ServerNoteSynchronizer(datasource)
	}

	override fun createNewEntity(): ApiProjectEntity.NoteEntity {
		return ApiProjectEntity.NoteEntity(
			id = 1,
			content = "Test Content",
			created = Instant.fromEpochSeconds(123),
			tags = setOf("alpha", "beta"),
		)
	}

	override fun createExistingEntity(): ApiProjectEntity.NoteEntity {
		return ApiProjectEntity.NoteEntity(
			id = 1,
			content = "Test Content Different",
			created = Instant.fromEpochSeconds(123),
			tags = setOf("alpha", "beta"),
			props = emptyMap(),
		)
	}

	@OptIn(InternalSerializationApi::class)
	@Test
	fun `Get Note Update Sequence - All the same`() = runTest {
		val userId = 1L

		val entityDefList = entityDefs()

		coEvery {
			datasource.getEntityDefsByType(OwnerId.unchecked(userId), any(), any())
		} returns entityDefList

		val entityIdSlot = slot<Int>()
		coEvery {
			datasource.loadEntity(
				OwnerId.unchecked(userId),
				any(),
				capture(entityIdSlot),
				any(),
				entityClazz.serializer()
			)
		} answers {
			return@answers SResult.success(entities[entityIdSlot.captured - 1])
		}
		val entityHashIdSlot = slot<Int>()
		coEvery {
			datasource.loadEntityHash(
				OwnerId.unchecked(userId),
				any(),
				capture(entityHashIdSlot),
			)
		} answers {
			return@answers SResult.success(entities[entityHashIdSlot.captured - 1].hash())
		}

		val clientState = ClientEntityState(
			entities = setOf(
				EntityHash(1, entities[0].hash()),
				EntityHash(2, entities[1].hash()),
				EntityHash(3, entities[2].hash()),
			)
		)

		val synchronizer = createSynchronizer()
		val result = synchronizer.getUpdateSequence(OwnerId.unchecked(userId), mockk(), clientState)

		assertEquals(emptyList(), result)
	}

	@Test
	fun `saving without a bag keeps the stored bag`() = runTest {
		val stored = createExistingEntity().copy(props = color("red", at = 1))
		mockStored(stored)

		val result = save(createNewEntity().copy(props = null), originalHash = stored.hash())

		assertTrue(isSuccess(result))
		assertEquals(createNewEntity().copy(props = color("red", at = 1)), savedEntity.captured)
	}

	@Test
	fun `saving merges the bag`() = runTest {
		val stored = createExistingEntity().copy(props = color("red", at = 1))
		mockStored(stored)

		val result = save(createNewEntity().copy(props = color("blue", at = 2)), originalHash = stored.hash())

		assertTrue(isSuccess(result))
		assertEquals(color("blue", at = 2), savedEntity.captured.props)
	}

	@Test
	fun `saving an older bag keeps the newer stored entry`() = runTest {
		val stored = createExistingEntity().copy(props = color("red", at = 3))
		mockStored(stored)

		save(createNewEntity().copy(props = color("blue", at = 2)), originalHash = stored.hash())

		assertEquals(color("red", at = 3), savedEntity.captured.props)
	}

	@Test
	fun `a forced save merges the bag`() = runTest {
		mockStored(createExistingEntity().copy(props = color("red", at = 1)))

		val result = save(
			createNewEntity().copy(props = color("blue", at = 2)),
			originalHash = "stale",
			force = true,
		)

		assertTrue(isSuccess(result))
		assertEquals(color("blue", at = 2), savedEntity.captured.props)
	}

	@Test
	fun `a forced save without a bag keeps the stored bag`() = runTest {
		mockStored(createExistingEntity().copy(props = color("red", at = 1)))

		save(createNewEntity().copy(props = null), originalHash = null, force = true)

		assertEquals(color("red", at = 1), savedEntity.captured.props)
	}

	@Test
	fun `a note saved over another note with its id takes only its own bag`() = runTest {
		val otherNote = createExistingEntity().copy(
			created = Instant.fromEpochSeconds(456),
			props = mapOf("board" to mapOf("place:0a1b2c3d" to PropertyEntry("1,2,0", at = 9))),
		)
		mockStored(otherNote)

		for (bag in listOf(color("blue", at = 2), null)) {
			val note = createNewEntity().copy(props = bag)

			assertTrue(isSuccess(save(note, originalHash = null)))

			assertEquals(note, savedEntity.captured)
		}
	}

	@Test
	fun `copies of a note created within the same second merge bags`() = runTest {
		mockStored(createExistingEntity().copy(created = Instant.fromEpochSeconds(123, 456_000_000), props = color("red", at = 1)))

		assertTrue(isSuccess(save(createNewEntity().copy(props = null), originalHash = null)))

		assertEquals(color("red", at = 1), savedEntity.captured.props)
	}

	@Test
	fun `matching content with a stale baseline is not a conflict`() = runTest {
		mockStored(createNewEntity().copy(props = color("red", at = 1)))

		val result = save(createNewEntity().copy(props = color("blue", at = 2)), originalHash = "stale")

		assertTrue(isSuccess(result))
		assertEquals(color("blue", at = 2), savedEntity.captured.props)
	}

	@Test
	fun `different content with a stale baseline still conflicts`() = runTest {
		mockStored(createExistingEntity().copy(props = null))

		val result = save(createNewEntity(), originalHash = "stale")

		assertFalse(isSuccess(result))
		val conflict = assertIs<EntityConflictException>(result.exception)
		assertEquals(emptyMap(), assertIs<ApiProjectEntity.NoteEntity>(conflict.entity).props)
		assertFalse(savedEntity.isCaptured)
	}

	@Test
	fun `a note saved over a missing row or one of another type is stored as sent`() = runTest {
		val note = createNewEntity().copy(props = color("blue", at = 2))
		listOf(
			EntityNotFound(note.id),
			EntityTypeConflictException(id = note.id, existingType = "scene", submittedType = "note"),
		).forEach { failure ->
			mockStored(createExistingEntity())
			coEvery {
				datasource.loadEntity(any(), any(), any(), any(), ApiProjectEntity.NoteEntity.serializer())
			} returns SResult.failure(failure)

			save(note, originalHash = null)

			assertEquals(note, savedEntity.captured)
		}
	}

	@Test
	fun `a bag that a note file can't hold is refused and nothing is stored`() = runTest {
		val entry = PropertyEntry("v", at = 1)
		val bad = mapOf(
			"lowest time" to color("red", at = Long.MIN_VALUE),
			"negative time" to color("red", at = -1),
			"time after the year 9999" to color("red", at = 253_402_300_800_000),
			"control character in a key" to mapOf("board" to mapOf("a" to entry, "a\u0001" to entry)),
			"delete character in a key" to mapOf("board" to mapOf("a\u007F" to entry)),
			"control character in an owner" to mapOf("board\u0001" to mapOf("a" to entry)),
			"control character in an owner without entries" to mapOf("board\u0001" to emptyMap()),
			"half a surrogate pair in a key" to mapOf("board" to mapOf("a?" to entry, "a\uD800" to entry)),
		)
		mockStored(createExistingEntity())

		for ((case, props) in bad) {
			for (force in listOf(false, true)) {
				val result = save(createNewEntity().copy(props = props), originalHash = null, force = force)

				assertFalse(isSuccess(result), case)
				assertIs<EntityValidationException>(result.exception, case)
				assertFalse(savedEntity.isCaptured, case)
			}
		}
	}

	@Test
	fun `a bag is not refused for its size or its values`() = runTest {
		val bag = mapOf(
			"board" to mapOf(
				"first" to PropertyEntry("x".repeat(MAX_OWNER_BYTES), at = 0),
				"last" to PropertyEntry("pasted\u0001\uD800\n", at = 253_402_300_799_999),
				"\uD83D\uDE00 é" to PropertyEntry(null, at = 1),
			),
		)
		mockStored(createExistingEntity())

		assertTrue(isSuccess(save(createNewEntity().copy(props = bag), originalHash = null)))

		assertEquals(bag, savedEntity.captured.props)
	}

	@Test
	fun `loading a note with no bag returns an empty one`() = runTest {
		mockStored(createExistingEntity().copy(props = null))

		val result = createSynchronizer().loadEntity(owner, mockk(), 1)

		assertTrue(isSuccess(result))
		assertEquals(emptyMap(), result.data.props)
	}

	@Test
	fun `update sequence lists a note whose bag differs`() = runTest {
		mockStoredBags(mapOf(1 to color("red", at = 1), 2 to color("red", at = 1)))

		val result = updateSequence(
			clientHash(1, PropertyBagHasher.hash(color("red", at = 1))),
			clientHash(2, PropertyBagHasher.hash(color("blue", at = 2))),
			clientHash(3, PropertyBagHasher.EMPTY),
		)

		assertEquals(listOf(2), result)
	}

	@Test
	fun `update sequence lists a note once and in id order`() = runTest {
		mockStoredBags(mapOf(1 to color("red", at = 1), 3 to color("red", at = 1)))

		val result = updateSequence(
			clientHash(1, PropertyBagHasher.EMPTY),
			EntityHash(2, "different", PropertyBagHasher.EMPTY),
			EntityHash(3, "different", PropertyBagHasher.EMPTY),
		)

		assertEquals(listOf(1, 2, 3), result)
	}

	@Test
	fun `update sequence ignores the bag when the client sent none`() = runTest {
		mockStoredBags(mapOf(1 to color("red", at = 1)))

		val result = updateSequence(clientHash(1, null), clientHash(2, null), clientHash(3, null))

		assertEquals(emptyList(), result)
	}

	@Test
	fun `update sequence skips a note with no stored bag when the client sent EMPTY`() = runTest {
		mockStoredBags(emptyMap())

		val result = updateSequence(
			clientHash(1, PropertyBagHasher.EMPTY),
			clientHash(2, PropertyBagHasher.EMPTY),
			clientHash(3, PropertyBagHasher.EMPTY),
		)

		assertEquals(emptyList(), result)
	}

	private val owner = OwnerId.unchecked(1L)
	private val savedEntity = slot<ApiProjectEntity.NoteEntity>()

	private fun color(value: String, at: Long): PropertyBag =
		mapOf("board" to mapOf("color" to PropertyEntry(value, at)))

	private fun mockStored(stored: ApiProjectEntity.NoteEntity) {
		coEvery {
			datasource.loadEntity(any(), any(), any(), any(), ApiProjectEntity.NoteEntity.serializer())
		} returns SResult.success(stored)
		coEvery { datasource.loadEntityHash(any(), any(), any()) } returns SResult.success(stored.hash())
		coEvery {
			datasource.storeEntity(any(), any(), capture(savedEntity), any(), ApiProjectEntity.NoteEntity.serializer())
		} returns SResult.success(Unit)
	}

	private suspend fun save(
		note: ApiProjectEntity.NoteEntity,
		originalHash: String?,
		force: Boolean = false,
	): SResult<Unit> = createSynchronizer().saveEntity(owner, mockk(), note, originalHash, force)

	private fun mockStoredBags(bags: Map<Int, PropertyBag>) {
		coEvery { datasource.getEntityDefsByType(any(), any(), any()) } returns entityDefs()
		val hashId = slot<Int>()
		coEvery { datasource.loadEntityHash(any(), any(), capture(hashId)) } answers {
			SResult.success(entities[hashId.captured - 1].hash())
		}
		coEvery { datasource.getEntityHashes(any(), any(), ApiProjectEntity.Type.NOTE) } returns
			entities.map { EntityHash(it.id, it.hash(), PropertyBagHasher.hash(bags[it.id])) }
	}

	private fun clientHash(id: Int, bagHash: String?) = EntityHash(id, entities[id - 1].hash(), bagHash)

	private suspend fun updateSequence(vararg client: EntityHash): List<Int> =
		createSynchronizer().getUpdateSequence(owner, mockk(), ClientEntityState(client.toSet()))

	private val entities = listOf(
		ApiProjectEntity.NoteEntity(
			id = 1,
			content = "Test Content 1",
			created = Instant.fromEpochSeconds(1)
		),
		ApiProjectEntity.NoteEntity(
			id = 2,
			content = "Test Content 1",
			created = Instant.fromEpochSeconds(12)
		),
		ApiProjectEntity.NoteEntity(
			id = 3,
			content = "Test Content 2",
			created = Instant.fromEpochSeconds(123)
		)
	)

	private fun entityDefs() = listOf(
		EntityDefinition(1, ApiProjectEntity.Type.NOTE),
		EntityDefinition(2, ApiProjectEntity.Type.NOTE),
		EntityDefinition(3, ApiProjectEntity.Type.NOTE),
	)
}
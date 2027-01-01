package com.github.kr328.clash.service.document

import android.content.Context
import android.provider.DocumentsContract
import com.github.kr328.clash.service.R
import com.github.kr328.clash.service.data.ImportedDao
import com.github.kr328.clash.service.data.Pending
import com.github.kr328.clash.service.data.PendingDao
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.service.util.pendingDir
import java.io.FileNotFoundException
import java.util.*

class Picker(private val context: Context) {
    private companion object {
        val ROOT_SCOPES = listOf(Path.Scope.Configuration, Path.Scope.Providers)
        val FLAGS_VIRTUAL = setOf(Flag.Virtual)
        val FLAGS_WRITABLE = setOf(Flag.Writable)
        val FLAGS_WRITABLE_DELETABLE = setOf(Flag.Writable, Flag.Deletable)
    }

    suspend fun list(path: Path): List<Document> {
        if (path.uuid == null) {
            return ImportedDao().queryAllUUIDs().map {
                pick(path.copy(uuid = it), false)
            }
        }

        if (path.scope == null) {
            return ROOT_SCOPES.map {
                pick(path.copy(scope = it), false)
            }
        }

        val parent = pick(path, false)

        if (parent !is FileDocument)
            return emptyList()

        return (parent.file.list() ?: emptyArray()).map {
            pick(path.copy(relative = (path.relative ?: emptyList()) + it), false)
        }
    }

    suspend fun pick(path: Path, writable: Boolean): Document {
        if (path.uuid == null) {
            return VirtualDocument(
                "",
                context.getString(R.string.application_name),
                DocumentsContract.Document.MIME_TYPE_DIR,
                0,
                0,
                FLAGS_VIRTUAL,
            )
        }

        val importedDao = ImportedDao()
        val pendingDao = PendingDao()

        if (writable) {
            cloneToPending(path.uuid, importedDao, pendingDao)
        }

        val imported = importedDao.queryByUUID(path.uuid)
        val pending = pendingDao.queryByUUID(path.uuid)

        if (path.scope == null) {
            if (writable)
                throw IllegalArgumentException("invalid open mode")

            return VirtualDocument(
                id = path.uuid.toString(),
                name = pending?.name ?: imported?.name
                ?: throw FileNotFoundException("profile not found"),
                mimeType = DocumentsContract.Document.MIME_TYPE_DIR,
                size = 0,
                updatedAt = 0,
                flags = FLAGS_VIRTUAL,
            )
        }

        if (path.relative == null) {
            if (path.scope == Path.Scope.Configuration) {
                val type = pending?.type ?: imported?.type
                ?: throw FileNotFoundException("profile not found")

                if (writable && type != Profile.Type.File)
                    throw IllegalArgumentException("invalid open mode")

                val flags: Set<Flag> = if (type == Profile.Type.Url)
                    emptySet()
                else
                    FLAGS_WRITABLE

                return FileDocument(
                    file = when {
                        pending != null -> context.pendingDir.resolve(pending.uuid.toString())
                        imported != null -> context.importedDir.resolve(imported.uuid.toString())
                        else -> throw FileNotFoundException("profile not found")
                    }.resolve("config.yaml"),
                    flags = flags,
                    idOverride = Paths.CONFIGURATION_ID,
                    nameOverride = context.getString(R.string.configuration_yaml)
                )
            } else {
                return FileDocument(
                    file = when {
                        pending != null -> context.pendingDir.resolve(pending.uuid.toString())
                        imported != null -> context.importedDir.resolve(imported.uuid.toString())
                        else -> throw FileNotFoundException("profile not found")
                    }.resolve("providers"),
                    idOverride = Paths.PROVIDERS_ID,
                    nameOverride = context.getString(R.string.provider_files),
                    flags = FLAGS_VIRTUAL
                )
            }
        }

        if (path.scope != Path.Scope.Providers)
            throw FileNotFoundException("invalid path")

        return FileDocument(
            file = when {
                pending != null -> context.pendingDir.resolve(pending.uuid.toString())
                imported != null -> context.importedDir.resolve(imported.uuid.toString())
                else -> throw FileNotFoundException("profile not found")
            }.resolve("providers").resolve(path.relative.joinToString(separator = "/")),
            flags = FLAGS_WRITABLE_DELETABLE
        )
    }

    private suspend fun cloneToPending(
        uuid: UUID,
        importedDao: ImportedDao,
        pendingDao: PendingDao,
    ) {
        if (pendingDao.queryByUUID(uuid) != null)
            return

        val imported =
            importedDao.queryByUUID(uuid) ?: throw FileNotFoundException("profile not found")

        pendingDao.insert(
            Pending(
                imported.uuid,
                imported.name,
                imported.type,
                imported.source,
                imported.interval,
                0,0,0,0,
                ageSecretKey = imported.ageSecretKey
            )
        )

        val source = context.importedDir.resolve(uuid.toString())
        val target = context.pendingDir.resolve(uuid.toString())

        target.deleteRecursively()
        source.copyRecursively(target)
    }
}
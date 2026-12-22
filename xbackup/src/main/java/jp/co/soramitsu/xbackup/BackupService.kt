/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2026, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0
*/

package jp.co.soramitsu.xbackup

import android.content.Context
import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import jp.co.soramitsu.xbackup.domain.AccountDatasource
import jp.co.soramitsu.xbackup.domain.AccountJsonMapper
import jp.co.soramitsu.xbackup.domain.BackupAccountCrypto
import jp.co.soramitsu.xbackup.domain.Storage
import jp.co.soramitsu.xbackup.domain.exceptions.AuthConsentException
import jp.co.soramitsu.xbackup.domain.exceptions.DecodingException
import jp.co.soramitsu.xbackup.domain.exceptions.DecryptionException
import jp.co.soramitsu.xbackup.domain.exceptions.FileNotFoundException
import jp.co.soramitsu.xbackup.domain.exceptions.InsufficientFilePermissions
import jp.co.soramitsu.xbackup.domain.exceptions.StorageQuotaExceeded
import jp.co.soramitsu.xbackup.domain.exceptions.UnauthorizedException
import jp.co.soramitsu.xbackup.domain.models.BackupAccountMeta
import jp.co.soramitsu.xbackup.domain.models.BackupAccountType
import jp.co.soramitsu.xbackup.domain.models.CryptoType
import jp.co.soramitsu.xbackup.domain.models.DecryptedBackupAccount
import jp.co.soramitsu.xbackup.domain.models.EncryptedBackupAccount
import jp.co.soramitsu.xbackup.domain.models.FileMeta
import jp.co.soramitsu.xbackup.domain.models.Json
import jp.co.soramitsu.xbackup.auth.AccountManagerTokenSource
import jp.co.soramitsu.xbackup.auth.PrefsGoogleAccountSource
import jp.co.soramitsu.xbackup.repository.GoogleDriveStorage
import jp.co.soramitsu.xbackup.repository.PrefsAccountDatasource
import kotlinx.coroutines.CancellationException

class BackupService internal constructor(
    private val context: Context,
    private val storage: Storage,
    private val accountJsonMapper: AccountJsonMapper,
    private val backupAccountCrypto: BackupAccountCrypto,
    private val accountDatastore: AccountDatasource,
) {
    suspend fun authorize(launcher: ActivityResultLauncher<Intent>): Boolean {
        return storage.signIn(context, launcher)
    }

    @Throws(
        UnauthorizedException::class,
        FileNotFoundException::class,
        AuthConsentException::class,
        StorageQuotaExceeded::class,
        InsufficientFilePermissions::class,
    )
    suspend fun saveBackupAccount(
        account: DecryptedBackupAccount,
        password: String,
    ) {
        val encryptedBackupAccount = backupAccountCrypto.encryptAccount(account, password)
        // Only files that are there before the upload count as older: of two phones saving at the
        // same time neither can delete the other's newer backup.
        val olderFiles = fileIdsOf(account.address)
        val file =
            accountJsonMapper.mapEncryptedAccountToJsonFile(
                context.cacheDir.absolutePath + java.io.File.separator,
                encryptedBackupAccount,
            )

        val content: String
        val fileId =
            try {
                content = file.readText()
                storage.saveFile(
                    context = context,
                    name = fileName(account.address),
                    description = account.name,
                    file = file,
                )
            } finally {
                file.delete()
            }

        accountDatastore.saveFileId(account.address, fileId)
        deleteOlderFiles(olderFiles - fileId, fileId, content, encryptedBackupAccount)
    }

    /**
     * Drive keeps every upload, so saving again left the older files, each still opening with the
     * password of its time. They go only once Drive gives the new file back unchanged, and one
     * that holds a form of the account the new file lacks (such as its phrase) stays. The new
     * backup is saved already: a failure here leaves them for the next save or delete.
     */
    private suspend fun deleteOlderFiles(
        olderFiles: List<String>,
        newFile: String,
        content: String,
        newAccount: EncryptedBackupAccount,
    ) {
        if (olderFiles.isEmpty()) return
        try {
            if (storage.getFileContent(context, newFile) != content) return
            deleteFiles(olderFiles.filter { holdsNothingBeyond(newAccount, it) })
        } catch (e: Throwable) {
            rethrowUnlessDriveFailure(e)
        }
    }

    /** A file that cannot be read as a backup may hold anything, so it does not count. */
    private suspend fun holdsNothingBeyond(newAccount: EncryptedBackupAccount, olderFile: String): Boolean {
        val older = try {
            accountJsonMapper.mapJsonStringToEncryptedAccount(storage.getFileContent(context, olderFile))
        } catch (e: DecodingException) {
            return false
        }
        val kept = newAccount.backupAccountType.map(String::lowercase)
        return older.backupAccountType.all { it.lowercase() in kept }
    }

    private fun fileName(address: String) = "$address.json"

    /** Every backup file of [address] in the signed-in Drive. */
    private suspend fun fileIdsOf(address: String): List<String> =
        storage.getListOfFileHeads(context).filter { it.fileName == fileName(address) }.map { it.fileId }

    /** Deletes [fileIds]; the error of a file that was not there any more when none was. */
    private suspend fun deleteFiles(fileIds: List<String>): FileNotFoundException? {
        var missing: FileNotFoundException? = null
        var deleted = false
        for (fileId in fileIds) {
            try {
                storage.deleteFile(context, fileId)
                deleted = true
            } catch (e: FileNotFoundException) {
                missing = e
            }
        }
        return missing.takeUnless { deleted }
    }

    @Throws(
        UnauthorizedException::class,
        FileNotFoundException::class,
        AuthConsentException::class,
        InsufficientFilePermissions::class,
    )
    suspend fun getBackupAccounts(): List<BackupAccountMeta> {
        // The known IDs are replaced only by an answer from Drive: without one, an account that
        // is backed up must not look as if it were not. Several files of one account are one
        // backup (importBackupAccount tries each).
        val files = storage.getListOfFileHeads(context)
            .distinctBy { it.fileName.substringBefore(".json") }
            .associateBy { it.fileName.substringBefore(".json") }
        accountDatastore.replaceAll(files.mapValues { (_, file) -> file.fileId })
        return files.map { (address, file) -> BackupAccountMeta(name = file.description, address = address) }
    }

    @Throws(UnauthorizedException::class, DecodingException::class, DecryptionException::class)
    suspend fun importBackupAccount(
        address: String,
        password: String,
    ): DecryptedBackupAccount {
        val fileId = accountDatastore.getFileId(address)
        val failures = mutableListOf<Throwable>()
        val first = readBackup(fileId, password, failures)
        if (first != null && first.openedByPassword()) return first
        // Earlier versions left several files of one account, each with the password it was saved
        // with, and the known one may be gone: try the others before giving up.
        val others = try {
            fileIdsOf(address) - fileId
        } catch (e: Throwable) {
            rethrowUnlessDriveFailure(e)
            emptyList()
        }
        var jsonOnly = first?.let { fileId to it }
        for (other in others) {
            val backup = readBackup(other, password, failures) ?: continue
            if (backup.openedByPassword()) {
                accountDatastore.saveFileId(address, other)
                return backup
            }
            if (jsonOnly == null) jsonOnly = other to backup
        }
        // Only its import can tell whether the password fits a JSON-only backup.
        jsonOnly?.let { (file, backup) ->
            if (file != fileId) accountDatastore.saveFileId(address, file)
            return backup
        }
        // A wrong password says more than a file that is gone.
        throw failures.firstOrNull { it is DecryptionException } ?: failures.first()
    }

    /** A backup of the JSON form alone is returned with any password: only its import checks it. */
    private fun DecryptedBackupAccount.openedByPassword() = backupAccountType.any { it != BackupAccountType.JSON }

    private suspend fun readBackup(
        fileId: String,
        password: String,
        failures: MutableList<Throwable>,
    ): DecryptedBackupAccount? =
        try {
            val fileContent = storage.getFileContent(context, fileId)
            val encryptedBackupAccount = accountJsonMapper.mapJsonStringToEncryptedAccount(fileContent)
            backupAccountCrypto.decryptAccount(encryptedBackupAccount, password)
        } catch (e: Throwable) {
            rethrowUnlessDriveFailure(e)
            failures += e
            null
        }

    /** A failed read or an unusable file is one thing; a cancelled job or a broken app is another. */
    private fun rethrowUnlessDriveFailure(e: Throwable) {
        if (e is CancellationException || e is Error) throw e
    }

    @Throws(UnauthorizedException::class, AuthConsentException::class)
    suspend fun getWebBackupAccounts(): List<BackupAccountMeta> {
        val webListOfFileHeads = storage.getWebListOfFileHeads(context)
        val ethereumFileIds = webListOfFileHeads.mapNotNull(::getWebEthereumFileId)

        return webListOfFileHeads.filter { it.fileId !in ethereumFileIds }.map {
            createWebBackupAccountMeta(it)
        }
    }

    private fun getWebEthereumFileId(it: FileMeta) =
        // web description format: <substrate google backup address>[/<ethereum json backup fileId>]
        it.description.split("/").getOrNull(1)

    private suspend fun createWebBackupAccountMeta(it: FileMeta): BackupAccountMeta {
        // web description format: <substrate google backup address>[/<ethereum json backup fileId>]
        val address = it.description.substringBefore("/")
        val ethereumFileId = it.description.split("/").getOrNull(1)
        // combine fileIds, so we can reach them both at import
        val combinedFileId = it.fileId + ethereumFileId?.let { "/$ethereumFileId" }.orEmpty()

        if (accountDatastore.getFileId(address).isEmpty()) {
            accountDatastore.saveFileId(address, combinedFileId)
        }

        return BackupAccountMeta(
            name = it.fileName.substringBefore(".json"),
            address = address,
        )
    }

    @Throws(UnauthorizedException::class, DecodingException::class, DecryptionException::class)
    suspend fun importWebBackupAccount(
        address: String,
        name: String,
    ): DecryptedBackupAccount {
        val combinedFileId = accountDatastore.getFileId(address)
        val (substrateJsonFileId, ethereumJsonFileId) = getWebFileIds(combinedFileId)

        val substrateJson = storage.getFileContent(context, substrateJsonFileId)
        val ethereumJson = ethereumJsonFileId?.let { storage.getFileContent(context, it) }
        return DecryptedBackupAccount(
            name = name,
            address = address,
//            any value, cryptoType not used when importing json
            cryptoType = CryptoType.ED25519,
            backupAccountType = listOf(BackupAccountType.JSON),
            json = Json(substrateJson, ethereumJson),
        )
    }

    private fun getWebFileIds(combinedFileId: String): Pair<String, String?> {
        // combinedFileId format: <substrate_fileId>[/<ethereum_fileId>] see createWebBackupAccountMeta()
        return with(combinedFileId.split("/")) {
            get(0) to getOrNull(1)
        }
    }

    suspend fun isAccountBackedUp(address: String): Boolean {
        return accountDatastore.getFileId(address).isNotEmpty()
    }

    @Throws(
        UnauthorizedException::class,
        AuthConsentException::class,
        FileNotFoundException::class,
        InsufficientFilePermissions::class,
    )
    suspend fun deleteBackupAccount(address: String) {
        // Every file of the account goes, not only the last one this phone knows.
        val known = accountDatastore.getFileId(address)
        val missing = deleteFiles((fileIdsOf(address) + known).filter(String::isNotEmpty).distinct())
        accountDatastore.removeFileId(address)
        missing?.let { throw it }
    }

    /** Forgets the Drive file IDs of accounts that are no longer on this phone. Drive is not asked. */
    suspend fun retainAccounts(addresses: Set<String>) = accountDatastore.retainOnly(addresses)

    @Throws(
        UnauthorizedException::class,
        FileNotFoundException::class,
        AuthConsentException::class,
        InsufficientFilePermissions::class,
    )
    suspend fun deleteAllAccounts() {
        storage.deleteAllFiles(context)
        accountDatastore.removeAllFields()
    }

    /** The known file IDs stay until the next listing: signing out deletes no backup. */
    suspend fun logout() {
        storage.logout(context)
    }

    companion object {
        /**
         * Drive access needs no client ID: Google identifies the app by its
         * package name and signing certificate (its Android OAuth client).
         */
        fun create(context: Context): BackupService {
            return BackupService(
                context.applicationContext,
                GoogleDriveStorage(
                    PrefsGoogleAccountSource(context),
                    AccountManagerTokenSource(context),
                ),
                AccountJsonMapper(),
                BackupAccountCrypto(),
                PrefsAccountDatasource(context),
            )
        }
    }
}

/*
This file is part of the SORA network and Polkaswap app.

Copyright (c) 2026, Polka Biome Ltd. All rights reserved.
SPDX-License-Identifier: Apache-2.0
*/

package jp.co.soramitsu.xbackup.domain.exceptions

import android.content.Intent

// Exceptions, not bare Throwables: a caller that handles any failure handles these too.
class UnauthorizedException(e: Exception? = null) : Exception(e)

class DecryptionException(e: Exception? = null) : Exception(e)

class DecodingException(e: Exception? = null) : Exception(e)

/** Google needs the user to grant Drive access again: launch [intent], then retry. */
class AuthConsentException(val intent: Intent, cause: Throwable? = null) : Exception(cause)

class FileNotFoundException(e: Exception) : Exception(e)

class StorageQuotaExceeded(e: Exception) : Exception(e)

class InsufficientFilePermissions(e: Exception) : Exception(e)

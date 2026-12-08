/*
 * SPDX-FileCopyrightText: 2015 - 2025 Rime community
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.osfans.trime.data.userdict

import com.osfans.trime.core.Rime

/** JNI entry points for the bundled librime_jni binary. The class and method names are its ABI. */
internal object UserDictManager {
    init {
        Rime.ensureLoaded()
    }

    @JvmStatic
    external fun getUserDictList(): Array<String>

    @JvmStatic
    external fun backupUserDict(dictName: String): Boolean

    @JvmStatic
    external fun restoreUserDict(snapshotFile: String): Boolean

    @JvmStatic
    external fun exportUserDict(dictName: String, textFile: String): Int

    @JvmStatic
    external fun importUserDict(dictName: String, textFile: String): Int

    /**
     * 删除 `<userDataDir>/<dictName>.userdb`。
     *
     * 调用前必须先 `finalize()` 引擎（见 `com.liyu.data.userdict.UserDictManager.clearUserDict`），
     * 否则引擎还持有 LevelDB 锁，删掉目录只会让它在已解链的文件上继续写。
     * 返回值：0 已删除，1 本来就没有，2 词典名非法，3 数据目录不可用，4 删除失败。
     */
    @JvmStatic
    external fun removeUserDict(dictName: String, userDataDir: String): Int
}

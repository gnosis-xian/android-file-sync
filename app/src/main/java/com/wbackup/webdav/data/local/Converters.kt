package com.wbackup.webdav.data.local

import androidx.room.TypeConverter
import com.wbackup.webdav.domain.model.BackupResultStatus
import com.wbackup.webdav.domain.model.BackupTrigger

/**
 * 枚举与字符串之间的 Room 类型转换。
 * 使用名称而非序号存储，避免后续新增枚举值时破坏历史数据。
 */
class Converters {

    @TypeConverter
    fun statusToString(value: BackupResultStatus): String = value.name

    @TypeConverter
    fun stringToStatus(value: String?): BackupResultStatus = BackupResultStatus.fromName(value)

    @TypeConverter
    fun triggerToString(value: BackupTrigger): String = value.name

    @TypeConverter
    fun stringToTrigger(value: String?): BackupTrigger = BackupTrigger.fromName(value)
}

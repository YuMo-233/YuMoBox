package com.example.yumoflatimagemanager.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import android.graphics.Color
import com.squareup.moshi.JsonClass

// 水印类型
enum class WatermarkType {
    TEXT,    // 文字水印
    IMAGE    // 图片水印
}

// 水印锚点位置（预设的初始位置）
enum class WatermarkAnchor {
    TOP_LEFT, TOP_CENTER, TOP_RIGHT,
    CENTER_LEFT, CENTER, CENTER_RIGHT,
    BOTTOM_LEFT, BOTTOM_CENTER, BOTTOM_RIGHT
}

// 水印保存选项
enum class WatermarkSaveOption {
    OVERWRITE,      // 覆盖原图
    CREATE_NEW      // 创建新文件
}

/**
 * 水印预设。
 *
 * 存储三层（ADR 0012）：`config/watermark_presets.json` 是**主存储**（公开目录、可人类查看、
 * 可拷贝换机），Room 表 `watermark_presets` 只是运行缓存，`watermarks/` 存图片水印的素材文件。
 * 所有尺寸类参数都是**相对目标图片的百分比**——同一预设在大图和小图上的视觉占比一致；
 * 透明度保持 0-255 不变。
 */
@JsonClass(generateAdapter = true)
@Entity(tableName = "watermark_presets")
data class WatermarkPreset(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val type: WatermarkType,

    // 文字水印参数
    val text: String? = null,
    val textSizePct: Float = 4.4f,   // 文字大小：相对目标图宽的百分比（旧 48px@1080 ≈ 4.4%）
    val textColor: Int = Color.WHITE,
    val textBold: Boolean = false,

    // 图片水印参数
    val imageFile: String? = null,   // 素材文件名（watermarks/ 目录内相对路径）；旧数据可能是 content:// 引用
    val imageScale: Float = 0.2f,    // 水印图宽 = 目标图宽 × imageScale

    // 通用参数
    val anchor: WatermarkAnchor = WatermarkAnchor.BOTTOM_RIGHT,
    val offsetXPct: Float = 1.85f,   // 锚点偏移：相对目标图宽的百分比（旧 20dp@1080 ≈ 1.85%）
    val offsetYPct: Float = 1.85f,   // 锚点偏移：相对目标图高的百分比
    val alpha: Int = 200,            // 透明度 (0-255)
    val rotation: Float = 0f,        // 旋转角度

    val createdAt: Long = System.currentTimeMillis(),
    val isDefault: Boolean = false
) : android.os.Parcelable {
    constructor(parcel: android.os.Parcel) : this(
        parcel.readLong(),
        parcel.readString() ?: "",
        WatermarkType.values()[parcel.readInt()],
        parcel.readString(),
        parcel.readFloat(),
        parcel.readInt(),
        parcel.readByte() != 0.toByte(),
        parcel.readString(),
        parcel.readFloat(),
        WatermarkAnchor.values()[parcel.readInt()],
        parcel.readFloat(),
        parcel.readFloat(),
        parcel.readInt(),
        parcel.readFloat(),
        parcel.readLong(),
        parcel.readByte() != 0.toByte()
    )

    override fun writeToParcel(parcel: android.os.Parcel, flags: Int) {
        parcel.writeLong(id)
        parcel.writeString(name)
        parcel.writeInt(type.ordinal)
        parcel.writeString(text)
        parcel.writeFloat(textSizePct)
        parcel.writeInt(textColor)
        parcel.writeByte(if (textBold) 1 else 0)
        parcel.writeString(imageFile)
        parcel.writeFloat(imageScale)
        parcel.writeInt(anchor.ordinal)
        parcel.writeFloat(offsetXPct)
        parcel.writeFloat(offsetYPct)
        parcel.writeInt(alpha)
        parcel.writeFloat(rotation)
        parcel.writeLong(createdAt)
        parcel.writeByte(if (isDefault) 1 else 0)
    }

    override fun describeContents(): Int {
        return 0
    }

    companion object CREATOR : android.os.Parcelable.Creator<WatermarkPreset> {
        override fun createFromParcel(parcel: android.os.Parcel): WatermarkPreset {
            return WatermarkPreset(parcel)
        }

        override fun newArray(size: Int): Array<WatermarkPreset?> {
            return arrayOfNulls(size)
        }
    }
}

// 应用水印时的临时状态（用户可拖动调整）
data class WatermarkState(
    val preset: WatermarkPreset,
    var currentX: Float,    // 当前位置X (0-1，相对位置)
    var currentY: Float,    // 当前位置Y (0-1，相对位置)
    var currentRotation: Float = preset.rotation,
    var currentAlpha: Int = preset.alpha,
    var currentScale: Float = 1.0f  // 当前缩放比例
)

// 单张图片的水印参数
data class ImageWatermarkParams(
    val imageUri: String,
    val watermarkX: Float,
    val watermarkY: Float,
    val watermarkScale: Float = 1.0f,
    val watermarkRotation: Float = 0f,
    val watermarkAlpha: Int = 200,
    val previewImageWidth: Int = 0  // 预览时图片的宽度，用于保存时缩放补偿
) : android.os.Parcelable {
    constructor(parcel: android.os.Parcel) : this(
        parcel.readString() ?: "",
        parcel.readFloat(),
        parcel.readFloat(),
        parcel.readFloat(),
        parcel.readFloat(),
        parcel.readInt(),
        parcel.readInt()
    )

    override fun writeToParcel(parcel: android.os.Parcel, flags: Int) {
        parcel.writeString(imageUri)
        parcel.writeFloat(watermarkX)
        parcel.writeFloat(watermarkY)
        parcel.writeFloat(watermarkScale)
        parcel.writeFloat(watermarkRotation)
        parcel.writeInt(watermarkAlpha)
        parcel.writeInt(previewImageWidth)
    }

    override fun describeContents(): Int {
        return 0
    }

    companion object CREATOR : android.os.Parcelable.Creator<ImageWatermarkParams> {
        override fun createFromParcel(parcel: android.os.Parcel): ImageWatermarkParams {
            return ImageWatermarkParams(parcel)
        }

        override fun newArray(size: Int): Array<ImageWatermarkParams?> {
            return arrayOfNulls(size)
        }
    }
}

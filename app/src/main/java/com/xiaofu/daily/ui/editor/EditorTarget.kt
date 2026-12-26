package com.xiaofu.daily.ui.editor

import com.xiaofu.daily.data.local.entity.RecordEntity

/** 全屏录入/编辑路由（体重、驱虫、疫苗、异常、就医、刷牙、碎碎念） */
sealed interface EditorTarget {
    val record: RecordEntity?
    val occurredAtMs: Long?

    data class Weight(
        override val record: RecordEntity? = null,
        override val occurredAtMs: Long? = null,
    ) : EditorTarget

    data class Deworm(
        override val record: RecordEntity? = null,
        override val occurredAtMs: Long? = null,
    ) : EditorTarget

    data class Vaccine(
        override val record: RecordEntity? = null,
        override val occurredAtMs: Long? = null,
    ) : EditorTarget

    data class Anomaly(
        override val record: RecordEntity? = null,
        override val occurredAtMs: Long? = null,
    ) : EditorTarget

    data class Vet(
        override val record: RecordEntity? = null,
        override val occurredAtMs: Long? = null,
    ) : EditorTarget

    data class Brush(
        override val record: RecordEntity? = null,
        override val occurredAtMs: Long? = null,
    ) : EditorTarget

    data class Moment(
        override val record: RecordEntity? = null,
        override val occurredAtMs: Long? = null,
    ) : EditorTarget
}

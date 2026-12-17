package io.gatta.core.ui.app

import io.gatta.core.AppStrings
import io.gatta.core.R

/** 导入只公开受控分类，文件内容与底层异常文本不进入界面。 */
internal fun characterCardImportMessage(code: String?): String? = when (code) {
    "CARD_V3_INVALID" -> AppStrings.get(R.string.ccim_000)
    "CARD_METADATA_MISSING" -> AppStrings.get(R.string.ccim_001)
    "CARD_INVALID_JSON" -> AppStrings.get(R.string.ccim_002)
    "CARD_TOO_LARGE" -> AppStrings.get(R.string.ccim_003)
    "CARD_INVALID_UTF8" -> AppStrings.get(R.string.ccim_004)
    "CARD_UNSUPPORTED_SPEC" -> AppStrings.get(R.string.ccim_005)
    "CARD_INVALID_PNG" -> AppStrings.get(R.string.ccim_006)
    "CARD_INVALID_DATA" -> AppStrings.get(R.string.ccim_007)
    else -> null
}

package io.gatta.core.gift.war

/**
 * 从对局记录里提炼玩家打法。
 *
 * 原则：**每一条观察都必须能用一句话解释清楚**，
 * 例如「你在 80% 的对局里开局三回合内出了侦察兵」。
 * 提炼不出可解释结论的维度，宁可不记，也不塞一个说不清的黑箱进去。
 *
 * 观察项刻意只做十几条。项数越多，每条越稀疏，最后变成一堆
 * 「样本量 1、可信度极低」的噪声，还不如不记。
 */
internal object WarAnalyzer {

    /** 观察项定义：key、给人看的标签、判定函数。 */
    private data class Probe(
        val key: String,
        val label: String,
        val test: (List<WarRecord>) -> Boolean,
    )

    private val probes: List<Probe> = listOf(
        Probe("opening.scout", "开局三回合内先出侦察兵") { records ->
            records.any { r ->
                r.actions.any {
                    it is WarAction.Recruit && it.side == WarSide.PLAYER &&
                        it.round <= 3 && it.unitId == UnitCatalog.SCOUT.id
                }
            }
        },
        Probe("opening.armor_first", "倾向于优先出重装甲") { records ->
            val firstPlayerUnit = records.firstNotNullOfOrNull { r ->
                r.actions.firstOrNull {
                    it is WarAction.Recruit && it.side == WarSide.PLAYER
                } as? WarAction.Recruit
            }
            firstPlayerUnit?.unitId == UnitCatalog.TANK.id
        },
        Probe("air.weak", "防空投入偏少") { records ->
            val playerAir = records.count { r ->
                r.actions.any {
                    it is WarAction.Recruit && it.side == WarSide.PLAYER &&
                        it.unitId == UnitCatalog.SAM.id
                }
            }
            val gattaAir = records.count { r ->
                r.actions.any {
                    it is WarAction.Recruit && it.side == WarSide.GATTA &&
                        it.unitId == UnitCatalog.ATTACK_AIRCRAFT.id
                }
            }
            gattaAir > 0 && playerAir * 2 < gattaAir + 1
        },
        Probe("flank", "喜欢绕侧翼而不走中路") { records ->
            records.any { r ->
                val moves = r.actions.filterIsInstance<WarAction.Move>()
                    .filter { it.side == WarSide.PLAYER }
                val lateral = moves.count { kotlin.math.abs(it.toX - it.fromX) >= 3 }
                val forward = moves.count { kotlin.math.abs(it.toY - it.fromY) >= 3 }
                lateral > forward
            }
        },
        Probe("capture.focus", "重视占领建筑") { records ->
            records.any { r ->
                r.actions.count { it is WarAction.Capture && it.side == WarSide.PLAYER } >= 3
            }
        },
        Probe("artillery.user", "常带火炮") { records ->
            records.any { r ->
                r.actions.any {
                    it is WarAction.Recruit && it.side == WarSide.PLAYER &&
                        it.unitId == UnitCatalog.ARTILLERY.id
                }
            }
        },
        Probe("aggressive", "整体偏进攻") { records ->
            records.any { r ->
                val attacks = r.actions.count { it is WarAction.Attack && it.side == WarSide.PLAYER }
                val moves = r.actions.count { it is WarAction.Move && it.side == WarSide.PLAYER }
                attacks > 0 && attacks * 2 >= moves
            }
        },
        Probe("endgame.slow", "每局回合数偏多") { records ->
            records.any { (it.finalSnapshot?.rounds ?: 0) >= 25 }
        },
    )

    /**
     * 用一局记录更新画像。
     *
     * 每个观察项单独判定：命中记 1，未命中记 0，
     * 分母是累计局数而不是本次记录，因此比例会随历史缓慢变化，
     * 不会被最近一局完全带偏。
     */
    fun update(profile: WarProfile, record: WarRecord, now: Long = System.currentTimeMillis()): WarProfile {
        val matches = profile.matches + 1
        val playerWins = profile.playerWins + if (record.result == WarResult.PLAYER_WIN) 1 else 0
        val gattaWins = profile.gattaWins + if (record.result == WarResult.GATTA_WIN) 1 else 0
        val draws = profile.draws + if (record.result == WarResult.DRAW) 1 else 0

        var traits = profile.traits
        // 只在这一局本身提供了可判定依据时才更新观察项。
        // 若某一局根本没发生相关行为（例如全程没出侦察兵），
        // 那既不算「命中」也不算「未命中」——把它算成未命中会系统性地压低比例。
        probes.forEach { probe ->
            val hit = probe.test(listOf(record))
            traits = WarProfile.mergeTrait(traits, probe.key, probe.label, hit, matches)
        }

        return WarProfile(
            matches = matches,
            playerWins = playerWins,
            gattaWins = gattaWins,
            draws = draws,
            traits = traits,
            updatedAt = now,
        )
    }

    /**
     * 把画像转成脚本生成时需要的信息。
     *
     * 只返回可信度达标的条目，且按可信度降序，
     * 让调用方在有限篇幅里优先使用最确定的判断。
     */
    fun hintsFor(profile: WarProfile): List<String> = profile.traits
        .filter { it.confidence >= WarProfile.MIN_CONFIDENCE && it.rate >= 0.5f }
        .sortedByDescending { it.confidence }
        .map { "${it.label}（${(it.rate * 100).toInt()}%，可信度 ${(it.confidence * 100).toInt()}%）" }
}

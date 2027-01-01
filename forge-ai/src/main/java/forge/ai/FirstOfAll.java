package forge.ai;

import forge.game.Game;
import forge.game.GameObject;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.combat.CombatUtil;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The AI plays what costs most first, so with four lands a mana rock for three went before Swords to Plowshares, turn after
 * turn, and it died to one Adeline who carried three Equipment. A creature that wins the game in two or three more attacks,
 * and that no blocker holds, is dealt with first.
 */
final class FirstOfAll {
    private FirstOfAll() {
    }

    /** The opposing creature that kills the AI soonest, when that is soon and nothing stands in its way. */
    static Card threat(final Player ai) {
        Card worst = null;
        int most = 3;
        for (final Player opponent : ai.getOpponents()) {
            for (final Card c : opponent.getCreaturesInPlay()) {
                if (!ComputerUtilCombat.canAttackNextTurn(c, ai) || ComputerUtilCard.isHarmlessCreature(ai, c)) {
                    continue;
                }
                final int damage = ComputerUtilCombat.damageIfUnblocked(c, ai, null, true) * (c.hasKeyword(Keyword.DOUBLE_STRIKE) ? 2 : 1);
                if (damage > most && damage * 3 >= ai.getLife() && !isHeld(ai, c)) {
                    most = damage;
                    worst = c;
                }
            }
        }
        return worst;
    }

    /** A creature of the AI's own can block it again and again, or takes it along. */
    private static boolean isHeld(final Player ai, final Card attacker) {
        for (final Card b : ai.getCreaturesInPlay()) {
            if (!CombatUtil.canBlock(attacker, b, true)) {
                continue;
            }
            final boolean kills = b.getNetCombatDamage() >= attacker.getLethalDamage() || b.hasKeyword(Keyword.DEATHTOUCH) && b.getNetCombatDamage() > 0;
            final boolean survives = attacker.getNetCombatDamage() < b.getLethalDamage() && !attacker.hasKeyword(Keyword.DEATHTOUCH);
            final boolean first = attacker.hasKeyword(Keyword.FIRST_STRIKE) || attacker.hasKeyword(Keyword.DOUBLE_STRIKE);
            if (survives && !attacker.hasKeyword(Keyword.TRAMPLE) || kills && !attacker.hasKeyword(Keyword.INDESTRUCTIBLE) && (survives || !first)) {
                return true;
            }
        }
        return false;
    }

    /** The removal spell to cast now, aimed at the threat, or null. The cheapest that does it. */
    static SpellAbility removal(final Player ai, final Iterable<SpellAbility> all, final Predicate<SpellAbility> accepts) {
        final Game game = ai.getGame();
        final PhaseHandler ph = game.getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ph.getPhase().isMain() || !game.getStack().isEmpty()) {
            return null;
        }
        final List<SpellAbility> answers = new ArrayList<>();
        for (final SpellAbility sa : all) {
            if (sa.isSpell() && sa.usesTargeting() && sa.getHostCard() != null && sa.getHostCard().isInZone(ZoneType.Hand) && takesAway(sa)
                    && sa.getPayCosts().getTotalMana() != null) {
                answers.add(sa);
            }
        }
        if (answers.isEmpty()) {
            return null;
        }
        final Card threat = threat(ai);
        if (threat == null) {
            return null;
        }
        answers.sort(Comparator.comparingInt((SpellAbility sa) -> sa.getPayCosts().getTotalMana().getCMC()));
        final Set<GameObject> others = new HashSet<>();
        for (final Player p : game.getPlayers()) {
            final CardCollectionView theirs = p.getCardsIn(ZoneType.Battlefield);
            for (final Card c : theirs) {
                if (!c.equals(threat)) {
                    others.add(c);
                }
            }
        }
        for (final SpellAbility sa : answers) {
            sa.setActivatingPlayer(ai);
            if (!sa.canTarget(threat)) {
                continue;
            }
            final boolean yes;
            try {
                sa.setAvoidedTargets(others);
                yes = accepts.test(sa) && sa.getTargets().contains(threat);
            } finally {
                sa.setAvoidedTargets(null);
            }
            if (yes) {
                if (AiController.DEBUG_CAST_AI) {
                    System.out.println("CastAiDebug: T" + ph.getTurn() + " " + ph.getPhase() + " " + ai.getName() + " first of all: " + sa.getHostCard().getName() + " for " + threat
                            + " at " + ai.getLife() + " life");
                }
                return sa;
            }
            sa.resetTargets();
        }
        return null;
    }

    private static boolean takesAway(final SpellAbility sa) {
        return sa.getMinTargets() <= 1 && (sa.getApi() == ApiType.Destroy || sa.getApi() == ApiType.DealDamage || sa.getApi() == ApiType.GainControl
                || sa.getApi() == ApiType.ChangeZone && "Battlefield".equals(sa.getParam("Origin")) && "Exile".equals(sa.getParam("Destination")));
    }
}

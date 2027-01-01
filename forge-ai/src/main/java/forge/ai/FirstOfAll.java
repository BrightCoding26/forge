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
 * turn, and it died to one Adeline who carried three Equipment. Before its creatures are cast it threw dice for the removal,
 * and after them the mana was gone: Despark stayed in hand with three dragons on the other side. So: a creature that wins
 * the game in two or three more attacks, and that no blocker holds, is dealt with first; and so is one that is worth more
 * than what can't be cast this turn because of it.
 */
final class FirstOfAll {
    /** What has to be worth removing before anything else is done: about a 4/4, or a 3/3 that flies. */
    private static final int WORTH_IT = 200;
    /** The creature the removal is meant for while the AI is asked about it. The AI thinks on a thread of its own. */
    private static final ThreadLocal<Card> AIM = new ThreadLocal<>();

    private FirstOfAll() {
    }

    /** {@link ComputerUtilCard#useRemovalNow} is not to throw dice for this one. */
    static boolean isAimedAt(final Card c) {
        return c != null && c == AIM.get();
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
        answers.sort(Comparator.comparingInt((SpellAbility sa) -> sa.getPayCosts().getTotalMana().getCMC()));
        answers.forEach(sa -> sa.setActivatingPlayer(ai));
        final Card threat = threat(ai);
        if (threat != null) {
            for (final SpellAbility sa : answers) {
                if (aim(ai, sa, threat, accepts)) {
                    note(ai, sa, threat, "at " + ai.getLife() + " life");
                    return sa;
                }
            }
        }
        return worthMore(ai, answers, all, accepts);
    }

    /** The removal whose target is worth more than what has to wait for it, when something has to. */
    private static SpellAbility worthMore(final Player ai, final List<SpellAbility> answers, final Iterable<SpellAbility> all, final Predicate<SpellAbility> accepts) {
        final List<Card> targets = new ArrayList<>();
        for (final Card c : ai.getOpponents().getCardsIn(ZoneType.Battlefield)) {
            if ((c.isCreature() || c.isPlaneswalker()) && !ComputerUtilCard.isHarmlessCreature(ai, c) && worth(c) >= WORTH_IT) {
                targets.add(c);
            }
        }
        if (targets.isEmpty()) {
            return null;
        }
        targets.sort(Comparator.comparingInt((Card c) -> -worth(c)).thenComparingInt(Card::getId));
        final List<int[]> plays = new ArrayList<>();
        final Set<Card> seen = new HashSet<>();
        for (final SpellAbility sa : all) {
            if (TurnPlan.isPermanentInHand(ai, sa) && seen.add(sa.getHostCard())) {
                sa.setActivatingPlayer(ai);
                plays.add(new int[] { TurnPlan.price(ai, sa), worth(sa.getHostCard()) });
            }
        }
        final int mana = ComputerUtilMana.getAvailableManaEstimate(ai, true);
        for (final SpellAbility sa : answers) {
            final int price = TurnPlan.price(ai, sa);
            if (price > mana) {
                continue;
            }
            final int lost = most(plays, mana) - most(plays, mana - price);
            int tries = 2;
            for (final Card c : targets) {
                if (worth(c) <= lost + 20 || tries == 0) {
                    break;
                }
                if (!sa.canTarget(c)) {
                    continue;
                }
                tries--;
                if (aim(ai, sa, c, accepts)) {
                    note(ai, sa, c, "worth " + worth(c) + ", and " + lost + " waits");
                    return sa;
                }
            }
        }
        return null;
    }

    /** The most that these plays, each a price and a worth, are worth together for this much mana. */
    private static int most(final List<int[]> plays, final int mana) {
        final int[] best = new int[Math.max(0, mana) + 1];
        for (final int[] play : plays) {
            for (int i = best.length - 1; i >= play[0]; i--) {
                best[i] = Math.max(best[i], best[i - play[0]] + play[1]);
            }
        }
        return best[best.length - 1];
    }

    private static int worth(final Card c) {
        if (c.isCreature()) {
            return Trade.value(c) + (c.isInPlay() ? ComputerUtilCard.removalEffectBonus(c) : 0);
        }
        if (c.isPlaneswalker()) {
            final int loyalty = c.isInPlay() ? c.getCurrentLoyalty() : Math.max(3, c.getCMC());
            return Math.min(320, 110 + 30 * loyalty);
        }
        return 60 + 30 * c.getCMC();
    }

    /** Whether the AI would cast it at this creature. Then it is aimed there. */
    private static boolean aim(final Player ai, final SpellAbility sa, final Card target, final Predicate<SpellAbility> accepts) {
        if (!sa.canTarget(target)) {
            return false;
        }
        final Set<GameObject> others = new HashSet<>();
        for (final Player p : ai.getGame().getPlayers()) {
            final CardCollectionView theirs = p.getCardsIn(ZoneType.Battlefield);
            for (final Card c : theirs) {
                if (!c.equals(target)) {
                    others.add(c);
                }
            }
        }
        boolean yes = false;
        try {
            AIM.set(target);
            sa.setAvoidedTargets(others);
            yes = accepts.test(sa) && sa.getTargets().contains(target);
        } finally {
            AIM.remove();
            sa.setAvoidedTargets(null);
        }
        if (!yes) {
            sa.resetTargets();
        }
        return yes;
    }

    private static void note(final Player ai, final SpellAbility sa, final Card target, final String why) {
        if (AiController.DEBUG_CAST_AI) {
            final PhaseHandler ph = ai.getGame().getPhaseHandler();
            System.out.println("CastAiDebug: T" + ph.getTurn() + " " + ph.getPhase() + " " + ai.getName() + " first of all: " + sa.getHostCard().getName() + " for " + target + " " + why);
        }
    }

    private static boolean takesAway(final SpellAbility sa) {
        return sa.getMinTargets() <= 1 && (sa.getApi() == ApiType.Destroy || sa.getApi() == ApiType.DealDamage || sa.getApi() == ApiType.GainControl
                || sa.getApi() == ApiType.ChangeZone && "Battlefield".equals(sa.getParam("Origin")) && "Exile".equals(sa.getParam("Destination")));
    }
}

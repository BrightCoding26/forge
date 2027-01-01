package forge.ai;

import forge.game.card.CardLists;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import forge.ai.ability.AnimateAi;
import forge.ai.ability.ProtectAi;
import forge.ai.ability.Threatened;
import forge.game.GameObject;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CounterEnumType;
import forge.game.combat.Combat;
import forge.game.cost.CostPayLife;
import forge.game.cost.CostSacrifice;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.ZoneType;

/**
 * Saves a permanent from the spell or ability on top of the stack, with whatever part of a card does it. The AI looked at the
 * first part only: Snakeskin Veil was "a +1/+1 counter" to it, so it let Murder take its best creature with the Veil in hand
 * and then gave the counter to another creature at the end of the turn. The same for Slip Out the Back, Gaea's Gift, Take Up
 * the Shield. Null means "no opinion", and nothing here may draw from the RNG.
 */
final class Rescue {
    private enum Shield { UNTARGETABLE, INDESTRUCTIBLE, GONE }

    /** A creature worth less than this (a token, a 1/1) is not worth a card. A 2/2 for two mana is at about 135. */
    private static final int WORTH_A_CARD = 130;

    private Rescue() {
    }

    static AiAbilityDecision judge(final Player ai, final SpellAbility sa) {
        if (sa.isPwAbility()) {
            return null;
        }
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (part.getApi() == ApiType.Animate && (part != sa || part.hasParam("Keywords")) && !sa.isActivatedAbility() && AnimateAi.onlyGrantsReturnWhenDies(part)) {
                return comesBack(ai, sa, part); // Malakir Rebirth, Supernatural Stamina
            }
        }
        if (!shields(sa)) {
            return null;
        }
        if (ai.getGame().getStack().isEmpty()) {
            if (!isOnlyACounter(sa) || ai.getCardsIn(ZoneType.Hand).size() >= ai.getMaxHandSize()) {
                return null;
            }
            // it is worth more than its counter: it waits for a spell or a fight
            return ai.getGame().getPhaseHandler().inCombat() ? counterInAFight(ai, sa) : TaughtCards.no(AiPlayDecision.AnotherTime);
        }
        final SpellAbility first = ai.getGame().getStack().peekAbility();
        final SpellAbility top = first != null && first.isWrapper() ? ((WrappedAbility) first).getWrappedAbility() : first;
        if (top == null || top.getActivatingPlayer() == null || !top.getActivatingPlayer().isOpponentOf(ai) || costsTooMuch(ai, sa)) {
            return null;
        }
        final CardCollection lost = lost(ai, top);
        final boolean givesItself = ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts());
        lost.removeIf(c -> givesItself ? c == sa.getHostCard() || sa.getHostCard().isCommander() || Trade.value(c) < Trade.value(sa.getHostCard()) + 30
                : !sa.isActivatedAbility() && !c.isCommander() && Trade.value(c) < WORTH_A_CARD);
        if (lost.isEmpty()) {
            return null;
        }
        lost.sort(Comparator.comparingInt((Card c) -> c.isCommander() ? -1000 : -Trade.value(c)).thenComparingInt(Card::getId));
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            final Set<Shield> has = shieldsOf(part, top);
            if (has.isEmpty() || !part.metConditions()) {
                continue;
            }
            final SpellAbility aimed = part.usesTargeting() ? part : aimOf(part);
            for (final Card c : lost) {
                if (stops(has, top, c) && !(leaves(part) && (c.isToken() || !c.getOwner().equals(ai))) && (aimed != null ? aimAt(sa, aimed, c) : reaches(ai, sa, part, c))) {
                    return TaughtCards.yes();
                }
            }
        }
        return sa.isSpell() && sa.getHostCard().isPermanent() && entersInTime(ai, sa, top, lost) ? TaughtCards.yes() : null;
    }

    /** The best of what the top of the stack takes from the AI, if hexproof or leaving the battlefield stops that. */
    static Card savedByHexproof(final Player ai, final SpellAbility sa) {
        if (ai.getGame().getStack().isEmpty() || costsTooMuch(ai, sa)) {
            return null;
        }
        final SpellAbility first = ai.getGame().getStack().peekAbility();
        final SpellAbility top = first != null && first.isWrapper() ? ((WrappedAbility) first).getWrappedAbility() : first;
        if (top == null || top.getActivatingPlayer() == null || !top.getActivatingPlayer().isOpponentOf(ai)) {
            return null;
        }
        final CardCollection lost = lost(ai, top);
        lost.removeIf(c -> !c.isCommander() && Trade.value(c) < WORTH_A_CARD || !sa.canTarget(c) || !stops(Set.of(Shield.UNTARGETABLE), top, c));
        lost.sort(Comparator.comparingInt((Card c) -> c.isCommander() ? -1000 : -Trade.value(c)).thenComparingInt(Card::getId));
        return lost.isEmpty() ? null : lost.getFirst();
    }

    /** A creature that the stack or this fight kills is given the way back. */
    private static AiAbilityDecision comesBack(final Player ai, final SpellAbility sa, final SpellAbility part) {
        final SpellAbility aimed = part.usesTargeting() ? part : aimOf(part);
        if (aimed == null || costsTooMuch(ai, sa)) {
            return null;
        }
        final SpellAbility top = ai.getGame().getStack().isEmpty() ? null : ai.getGame().getStack().peekAbility();
        if (top != null && (top.getApi() == ApiType.ChangeZone || top.getApi() == ApiType.ChangeZoneAll) && !"Graveyard".equals(top.getParam("Destination"))) {
            return TaughtCards.no(AiPlayDecision.AnotherTime); // what is exiled, or goes back to the hand, does not die
        }
        for (final Card c : Threatened.among(ai, null, CardLists.getTargetableCards(ai.getCreaturesInPlay(), aimed))) {
            if (!c.isToken() && Trade.value(c) >= WORTH_A_CARD && aimAt(sa, aimed, c)) {
                return TaughtCards.yes();
            }
        }
        return sa == aimed ? null : TaughtCards.no(AiPlayDecision.AnotherTime);
    }

    /** Starlit Mantle, Guardian of Faith: the permanent comes down first, and then its entering ability, both before the spell it answers. */
    private static boolean entersInTime(final Player ai, final SpellAbility sa, final SpellAbility top, final CardCollection lost) {
        for (final SpellAbility entering : enteringAbilities(sa.getHostCard())) {
            entering.setActivatingPlayer(ai);
            for (SpellAbility part = entering; part != null; part = part.getSubAbility()) {
                final Set<Shield> has = shieldsOf(part, top);
                if (has.isEmpty()) {
                    continue;
                }
                final SpellAbility aimed = part.usesTargeting() ? part : aimOf(part);
                for (final Card c : lost) {
                    if (!stops(has, top, c)) {
                        continue;
                    }
                    if ("Enchanted".equals(part.getParam("Defined")) ? sa.usesTargeting() && aimAt(sa, sa, c)
                            : aimed != null ? aimed.canTarget(c) : reaches(ai, entering, part, c)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Elvish Visionary: to play it again is worth something. */
    static boolean entersWithAGift(final Card card) {
        for (final SpellAbility sa : enteringAbilities(card)) {
            if (sa.getApi() == ApiType.Draw || sa.getApi() == ApiType.Token || sa.getApi() == ApiType.GainLife || sa.getApi() == ApiType.Dig
                    || sa.getApi() == ApiType.ChangeZone || sa.getApi() == ApiType.Destroy || sa.getApi() == ApiType.DealDamage) {
                return true;
            }
        }
        return false;
    }

    private static List<SpellAbility> enteringAbilities(final Card card) {
        final List<SpellAbility> out = new ArrayList<>();
        for (final Trigger t : card.getTriggers()) {
            if (t.getMode() == TriggerType.ChangesZone && "Battlefield".equals(t.getParam("Destination")) && "Card.Self".equals(t.getParam("ValidCard")) && t.ensureAbility() != null) {
                out.add(t.ensureAbility());
            }
        }
        return out;
    }

    /** The target of an entering ability that came down for this, chosen while the spell it answers is still on the stack. */
    static boolean aimTrigger(final Player ai, final SpellAbility sa) {
        if (ai.getGame().getStack().isEmpty() || !sa.usesTargeting() || !sa.isTrigger()) {
            return false;
        }
        final AiAbilityDecision rescue = judge(ai, sa);
        return rescue != null && rescue.willingToPlay();
    }

    // -- what it can do ----------------------------------------------------------------------

    private static boolean shields(final SpellAbility sa) {
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (part.getApi() == ApiType.Phases || part.getApi() == ApiType.Protection || leaves(part) || !keywordShields(part).isEmpty()) {
                return true;
            }
        }
        if (!sa.isSpell() || !sa.getHostCard().isPermanent() || !sa.getHostCard().hasKeyword(Keyword.FLASH)) {
            return false;
        }
        for (final SpellAbility entering : enteringAbilities(sa.getHostCard())) {
            for (SpellAbility part = entering; part != null; part = part.getSubAbility()) {
                if (part.getApi() == ApiType.Phases || part.getApi() == ApiType.Protection || leaves(part) || !keywordShields(part).isEmpty()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Siren's Ruse: a creature of the AI's leaves and comes back at once or later this turn. */
    private static boolean leaves(final SpellAbility part) {
        if (part.getApi() != ApiType.ChangeZone || !part.usesTargeting() || !"Battlefield".equals(part.getParam("Origin")) || !"Exile".equals(part.getParam("Destination"))
                || !part.getParamOrDefault("ValidTgts", "").matches(".*You(Ctrl|Own).*")) {
            return false;
        }
        for (SpellAbility later = part.getSubAbility(); later != null; later = later.getSubAbility()) {
            if (later.getApi() == ApiType.ChangeZone && "Battlefield".equals(later.getParam("Destination"))) {
                return true;
            }
        }
        return false;
    }

    private static Set<Shield> keywordShields(final SpellAbility part) {
        final Set<Shield> out = EnumSet.noneOf(Shield.class);
        if (part.getApi() == ApiType.Effect && part.hasParam("StaticAbilities")) {
            // Legolas's Quick Reflexes: "until end of turn, it gains hexproof, reach, and ..."
            for (final String name : part.getParam("StaticAbilities").split(",")) {
                final String text = part.getSVar(name.trim());
                final int at = text.indexOf("AddKeyword$ ");
                if (at >= 0 && text.contains("IsRemembered")) {
                    addKeywords(out, text.substring(at + 12).split(" \\|")[0]);
                }
            }
            return out;
        }
        if (part.getApi() != ApiType.Pump && part.getApi() != ApiType.PumpAll && part.getApi() != ApiType.Animate && part.getApi() != ApiType.AnimateAll) {
            return out;
        }
        for (final String param : List.of("KW", "KWChoice", "Keywords")) {
            addKeywords(out, part.getParamOrDefault(param, ""));
        }
        return out;
    }

    private static void addKeywords(final Set<Shield> out, final String keywords) {
        for (final String keyword : keywords.split(" & |,")) {
            switch (keyword.trim()) {
            case "Hexproof", "Shroud" -> out.add(Shield.UNTARGETABLE);
            case "Indestructible" -> out.add(Shield.INDESTRUCTIBLE);
            default -> { }
            }
        }
    }

    private static Set<Shield> shieldsOf(final SpellAbility part, final SpellAbility top) {
        if (part.getApi() == ApiType.Phases || leaves(part)) {
            return EnumSet.of(Shield.GONE);
        }
        if (part.getApi() == ApiType.Protection) {
            return ProtectAi.toProtectFrom(top.getHostCard(), part) != null ? EnumSet.of(Shield.UNTARGETABLE) : EnumSet.noneOf(Shield.class);
        }
        return keywordShields(part);
    }

    /** Snakeskin Veil and its like: without the shield there is only a +1/+1 counter. */
    private static boolean isOnlyACounter(final SpellAbility sa) {
        return sa.isSpell() && sa.getApi() == ApiType.PutCounter && "P1P1".equals(sa.getParam("CounterType")) && sa.getHostCard().isInstant()
                && "1".equals(sa.getParamOrDefault("CounterNum", "1")) && !sa.isKicked();
    }

    /**
     * The AI gave the counter to an attacker that nobody blocked: one more damage for Snakeskin Veil, and none at all for
     * Slip Out the Back, which takes the attacker out of the combat.
     */
    private static AiAbilityDecision counterInAFight(final Player ai, final SpellAbility sa) {
        final Combat combat = ai.getGame().getCombat();
        boolean phases = false;
        for (SpellAbility part = sa.getSubAbility(); part != null; part = part.getSubAbility()) {
            phases |= part.getApi() == ApiType.Phases;
        }
        final CardCollection own = CardLists.getTargetableCards(ai.getCreaturesInPlay(), sa);
        own.sort(Comparator.comparingInt((Card c) -> c.isCommander() ? -1000 : -Trade.value(c)).thenComparingInt(Card::getId));
        final CardCollection dying = Threatened.among(ai, null, own);
        for (final Card c : own) {
            final boolean fights = combat != null && (combat.isAttacking(c) && !combat.getBlockers(c).isEmpty() || combat.isBlocking(c));
            if (fights && (c.isCommander() || Trade.value(c) >= WORTH_A_CARD)
                    && (phases ? dying.contains(c) : ComputerUtilCard.shouldPumpCard(ai, sa, c, 1, 1, new ArrayList<>())) && aimAt(sa, sa, c)) {
                return TaughtCards.yes();
            }
        }
        if (!phases && combat != null && combat.getAttackingPlayer() == ai && ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            for (final Player p : ai.getOpponents()) {
                final List<Card> through = new ArrayList<>();
                combat.getAttackersOf(p).forEach(a -> {
                    if (combat.getBlockers(a).isEmpty()) {
                        through.add(a);
                    }
                });
                if (!through.isEmpty() && ComputerUtilCombat.sumDamageIfUnblocked(through, p) + 1 == p.getLife() && aimAt(sa, sa, through.get(0))) {
                    return TaughtCards.yes(); // the last point of damage
                }
            }
        }
        return TaughtCards.no(AiPlayDecision.AnotherTime);
    }

    private static boolean costsTooMuch(final Player ai, final SpellAbility sa) {
        final CostPayLife life = sa.getPayCosts().getCostPartByType(CostPayLife.class);
        return sa.getPayCosts().hasSpecificCostType(CostSacrifice.class) && !ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts()) || life != null && life.getAbilityAmount(sa) > ai.getLife() / 4;
    }

    // -- what is in danger -------------------------------------------------------------------

    /** What the AI will have lost when the top of the stack has resolved. */
    private static CardCollection lost(final Player ai, final SpellAbility top) {
        final CardCollection out = new CardCollection();
        for (final GameObject o : ComputerUtil.predictThreatenedObjects(ai, null, true)) {
            if (o instanceof Card c && c.getController().equals(ai) && c.isInPlay() && !c.isLand()) {
                out.add(c);
            }
        }
        for (SpellAbility part = top; part != null; part = part.getSubAbility()) {
            final boolean away = part.getApi() == ApiType.ChangeZone && ("Hand".equals(part.getParam("Destination")) || "Library".equals(part.getParam("Destination")));
            final boolean shrinks = part.getApi() == ApiType.PutCounter && "M1M1".equals(part.getParam("CounterType"));
            if (!away && !shrinks || !part.usesTargeting()) {
                continue;
            }
            for (final Card c : part.getTargets().getTargetCards()) {
                if (!c.getController().equals(ai) || !c.isInPlay() || !c.canBeTargetedBy(top) || out.contains(c)) {
                    continue;
                }
                // a hand is not a graveyard: only what is dear to cast again, or does not come back
                if (away ? c.isToken() || "Library".equals(part.getParam("Destination")) || c.getCMC() >= 4 || c.isEnchanted() || c.hasCounters()
                        : c.isCreature() && c.canReceiveCounters(CounterEnumType.M1M1)
                        && AbilityUtils.calculateAmount(top.getHostCard(), part.getParamOrDefault("CounterNum", "1"), part) >= c.getNetToughness()) {
                    out.add(c);
                }
            }
        }
        return out;
    }

    private static boolean stops(final Set<Shield> has, final SpellAbility top, final Card c) {
        if (has.contains(Shield.GONE)) {
            return true;
        }
        boolean aimed = false;
        boolean other = false; // something that indestructible does not help against
        for (SpellAbility part = top; part != null; part = part.getSubAbility()) {
            final boolean here = part.usesTargeting() && part.getTargets().contains(c);
            aimed |= here;
            if (here || !part.usesTargeting()) {
                other |= part.getApi() == ApiType.ChangeZone || part.getApi() == ApiType.ChangeZoneAll || part.getApi() == ApiType.GainControl
                        || part.getApi() == ApiType.Attach || part.getApi() == ApiType.PutCounter || part.getApi() == ApiType.PutCounterAll
                        || (part.getApi() == ApiType.Pump || part.getApi() == ApiType.PumpAll) && part.hasParam("NumDef");
            }
        }
        return has.contains(Shield.UNTARGETABLE) && aimed && !top.getHostCard().hasKeyword("CARDNAME can target permanents with hexproof as though they didn't have hexproof.")
                || has.contains(Shield.INDESTRUCTIBLE) && !other;
    }

    // -- where it goes -----------------------------------------------------------------------

    /** The part whose target this part is about ("Defined$ Targeted"), or null. */
    private static SpellAbility aimOf(final SpellAbility part) {
        final String defined = part.getApi() == ApiType.Effect ? part.getParamOrDefault("RememberObjects", "Self") : part.getParamOrDefault("Defined", part.getParent() != null && part.getApi() != ApiType.PumpAll && part.getApi() != ApiType.AnimateAll ? "" : "Self");
        if (!defined.isEmpty() && !defined.startsWith("Targeted") && !defined.startsWith("ParentTarget")) {
            return null;
        }
        for (SpellAbility p = part.getParent(); p != null; p = p.getParent()) {
            if (p.usesTargeting()) {
                return p;
            }
        }
        return null;
    }

    private static boolean aimAt(final SpellAbility sa, final SpellAbility aimed, final Card c) {
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (part.usesTargeting()) {
                if (part != aimed && part.getMinTargets() > 0) {
                    return false;
                }
                part.resetTargets();
            }
        }
        if (sa.costHasManaX()) {
            sa.setXManaCostPaid(aimed.getParamOrDefault("TargetMax", "").contains("X") ? 1 : 0);
        }
        if (!aimed.canTarget(c)) {
            return false;
        }
        aimed.getTargets().add(c);
        return aimed.isTargetNumberValid();
    }

    private static boolean reaches(final Player ai, final SpellAbility sa, final SpellAbility part, final Card c) {
        for (SpellAbility p = sa; p != null; p = p.getSubAbility()) {
            if (p.usesTargeting()) {
                return false;
            }
        }
        if (part.getApi() == ApiType.PumpAll || part.getApi() == ApiType.AnimateAll) {
            return c.isValid(part.getParamOrDefault("ValidCards", "").split(","), ai, sa.getHostCard(), part);
        }
        return AbilityUtils.getDefinedCards(sa.getHostCard(), part.getParamOrDefault("Defined", "Self"), part).contains(c);
    }

    /** For "gains your choice of": what saves the card from the top of the stack or from this fight, or null. */
    static String keywordFor(final Player ai, final List<String> options, final Card c) {
        if (c == null || !c.getController().equals(ai) || ai.getGame().getStack().isEmpty() && !ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            return null;
        }
        final List<GameObject> threatened = ComputerUtil.predictThreatenedObjects(ai, null, false);
        if (!threatened.contains(c)) {
            return null;
        }
        for (final String option : List.of("Hexproof", "Shroud", "Indestructible")) {
            if (options.contains(option)) {
                return option;
            }
        }
        return null;
    }
}

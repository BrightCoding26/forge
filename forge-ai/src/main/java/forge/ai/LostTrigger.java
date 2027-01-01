package forge.ai;

import java.util.List;
import forge.game.phase.PhaseHandler;
import forge.game.zone.ZoneType;
import forge.game.card.CardLists;
import forge.game.card.CardUtil;
import forge.game.trigger.TriggerType;
import forge.ai.simulation.LegalityGuard;
import forge.game.keyword.Keyword;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;

/**
 * A permanent whose entering ability, or first Saga chapter, the AI would not choose right now.
 *
 * AiController.checkETBEffects vetoes the whole card for that, and it is right to when the ability would
 * hurt: "when this enters, sacrifice a creature". But most of these refusals only mean that the ability
 * has nothing good to do yet -- no card in the graveyard to return, "up to one target" with no target
 * worth it, a creature to give deathtouch to that is not fighting -- and then casting the card costs
 * nothing but the lost bonus. Astelli Reclaimer, a 5/4 flyer for five, was never cast in any game, and
 * neither was Dowsing Device. So: such an ability no longer holds the card back when the rest of the
 * card is worth its mana, or when there is mana to spare and nothing better came of waiting.
 */
public final class LostTrigger {
    /** With this much more mana than the card costs, holding it for a better moment wastes more than the bonus. */
    private static final int SPARE_MANA = 2;

    private LostTrigger() {
    }

    /** Whether to cast {@code card} although {@code refused}, its entering ability, would come to nothing. */
    static boolean worthCasting(final Player ai, final SpellAbility cast, final Card card, final SpellAbility refused,
            final Trigger trigger) {
        if (card.getName().equals("Lost in the Maze")) {
            return TempoPlans.mazeX(ai, cast) > 0; // X is not known yet when the trigger is asked about
        }
        if (keepsForACreature(ai, card, refused)) {
            return false;
        }
        if (OddJobs.goodFirstChapter(ai, card) || OddJobs.sweepIsFine(ai, card, refused)) {
            return !canWait(ai, card);
        }
        if (helpsOnlyItself(ai, card, refused)) {
            return !canWait(ai, card) || card.isAura();
        }
        if (refused.getApi() == ApiType.Draw && !refused.usesTargeting() && drawsOnceItIsThere(ai, cast, card, refused)) {
            return restIsHarmless(ai, refused);
        }
        if (Trade.drawsByPower(refused) && refused.getApi() == ApiType.Sacrifice) {
            return Trade.forCards(ai, refused, CardLists.filter(ai.getCreaturesInPlay(), c -> c != card), -60) != null; // its own body comes on top
        }
        return !canWait(ai, card) && harmless(ai, refused) && (goodWithoutIt(card, trigger) || card.isCreature() && Overlooked.heldTooLong(ai, card, 6)
                || ((!LegalityGuard.isHostile(refused) || refused.getParamOrDefault("ValidTgts", "").contains("YouCtrl")) && manaToSpare(ai, cast, card)));
    }

    /** Perennial Gravewarden: "it gets +1/+1"; Kraul Harpooner; Starlit Mantle: "enchanted creature gains hexproof", and nothing is enchanted yet. */
    private static boolean helpsOnlyItself(final Player ai, final Card card, final SpellAbility sa) {
        if (card.isAura() && sa.getApi() == ApiType.AlterAttribute && "Enchanted".equals(sa.getParam("Defined"))) {
            return restIsHarmless(ai, sa); // Convenient Target: "suspect enchanted creature"
        }
        return !sa.usesTargeting() && (sa.getApi() == ApiType.Pump || sa.getApi() == ApiType.PutCounter) && helpsItsTarget(sa)
                && (sa.getParamOrDefault("Defined", "Self").equals("Self") || card.isAura() && "Enchanted".equals(sa.getParam("Defined")))
                && restIsHarmless(ai, sa);
    }

    /** The Spirit Oasis counts itself among the Shrines, Sage's Reverie among the Auras, Gadwick draws the X he is cast for. */
    private static boolean drawsOnceItIsThere(final Player ai, final SpellAbility cast, final Card card, final SpellAbility draw) {
        final String count = draw.getSVar(draw.getParamOrDefault("NumCards", "1"));
        if (count.equals("Count$xPaid")) {
            final Integer was = cast.getXManaCostPaid();
            final boolean enough = cast.costHasManaX() && ComputerUtilCost.setMaxXValue(cast, ai, false) >= 2;
            cast.setXManaCostPaid(was);
            return enough;
        }
        if (!count.startsWith("Count$Valid ") || count.contains("$Greatest") || count.contains("/")) {
            return false;
        }
        final String whom = count.substring("Count$Valid ".length());
        return whom.startsWith("Aura.") ? card.isAura() : card.isValid(whom.split(","), ai, card, draw);
    }

    /** The same for a card whose entering ability has nothing to aim at, which is asked before the trigger is. */
    static boolean worthCastingWithoutTarget(final Player ai, final SpellAbility cast, final Card card) {
        if (canWait(ai, card)) {
            return false;
        }
        for (final Trigger t : card.getTriggers()) {
            final SpellAbility sa = "Battlefield".equals(t.getParam("Destination")) ? t.ensureAbility() : null;
            if (sa == null || !sa.usesTargeting() || sa.getMinTargets() == 0) {
                continue;
            }
            sa.setActivatingPlayer(ai);
            if (!sa.getTargetRestrictions().getZone().contains(ZoneType.Stack) && sa.getTargetRestrictions().hasCandidates(sa)) {
                continue; // LegalityGuard found only the AI's own permanents to hurt, or this one is fine
            }
            return !keepsForACreature(ai, card, sa) && (goodWithoutIt(card, t) || card.isCreature() && Overlooked.heldTooLong(ai, card, 6) || (!LegalityGuard.isHostile(sa) && manaToSpare(ai, cast, card)));
        }
        return false;
    }

    /**
     * Airbender Ascension on the second turn, before the opponent has a creature: the removal is most of such a card, and it has
     * no body to attack with. It waits until there are three lands more than it costs; by then something has turned up.
     */
    private static boolean keepsForACreature(final Player ai, final Card card, final SpellAbility sa) {
        return !card.isCreature() && !card.isPlaneswalker() && !card.isAura() && !canAttackWithIt(ai, card) && sa.usesTargeting()
                && (sa.getApi() == ApiType.Airbend || takesSomethingAway(sa)) && ai.getLandsInPlay().size() < card.getCMC() + 3;
    }

    /** Skysovereign, Consul Flagship: a 6/5 with flying and a crew for it is no removal spell that waits for a victim. */
    private static boolean canAttackWithIt(final Player ai, final Card card) {
        return card.getType().hasSubtype("Vehicle") && card.getNetPower() >= 3 && card.hasKeyword(Keyword.CREW)
                && ai.getCreaturesInPlay().stream().filter(c -> !c.equals(card)).mapToInt(LooseEnds::power).sum() >= card.getKeywordMagnitude(Keyword.CREW);
    }

    /**
     * Snapcaster Mage, Tishana's Tidebinder, Nowhere to Run: what has flash keeps its ability until there is something for it.
     * Without that, only a creature comes down, at the end of the opponent's turn with mana that nothing else will use, or to
     * save its player.
     */
    private static boolean canWait(final Player ai, final Card card) {
        if (!card.hasKeyword(Keyword.FLASH) || (card.isCreature() && ComputerUtil.aiLifeInDanger(ai, true, 0))) {
            return false;
        }
        if (card.isCreature() && Overlooked.heldTooLong(ai, card, 6) || card.isEquipment() && Overlooked.heldTooLong(ai, card, 4)) {
            return false;
        }
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return !(card.isCreature() && ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn()) && ai.getLandsInPlay().size() >= card.getCMC() + 2);
    }

    /** Grim Haruspex: cast face down for three and turned up for more, although the card itself could be paid for. A card that does something when it is turned up may still start face down. */
    static boolean betterFaceUp(final Player ai, final SpellAbility faceDown) {
        for (final Card c : ai.getCardsIn(ZoneType.Hand)) {
            if (!c.equals(faceDown.getHostCard())) {
                continue;
            }
            for (final SpellAbility up : c.getSpellAbilities()) {
                if (up.isSpell() && !up.isCastFaceDown() && up.getPayCosts().getTotalMana() != null
                        && (up.getPayCosts().getTotalMana().getCMC() <= 3 || c.getTriggers().stream().noneMatch(t -> t.getMode() == TriggerType.TurnFaceUp))) {
                    up.setActivatingPlayer(ai);
                    if (ComputerUtilCost.canPayCost(up, ai, false)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Frilled Mystic: "flash; when it enters, you may counter target spell". It is kept for a spell, not played as a plain 3/2. */
    static boolean waitsForATarget(final Player ai, final Card card, final SpellAbility sa) {
        if (sa == null || !sa.usesTargeting() || !takesSomethingAway(sa) || !canWait(ai, card)) {
            return false;
        }
        sa.setActivatingPlayer(ai);
        return !sa.getTargetRestrictions().hasCandidates(sa);
    }

    /** It is aimed at the opponent: removal, a counterspell, or a smaller creature. */
    private static boolean takesSomethingAway(final SpellAbility sa) {
        if (sa.getParamOrDefault("ValidTgts", "").contains("YouCtrl")) {
            return false; // Restoration Angel
        }
        return LegalityGuard.isHostile(sa) || sa.isCurse()
                || sa.getApi() == ApiType.Pump && (sa.getParamOrDefault("NumAtt", "").startsWith("-") || sa.getParamOrDefault("NumDef", "").startsWith("-"))
                || sa.getApi() == ApiType.PutCounter && "M1M1".equals(sa.getParam("CounterType"));
    }

    /** Artifacts or lands of the AI's own become creatures that can attack, until the turn ends. */
    public static boolean makesAttackers(final SpellAbility sa) {
        return sa.getApi() == ApiType.AnimateAll && !sa.usesTargeting() && !sa.hasParam("Duration")
                && sa.getParamOrDefault("ValidCards", "").matches("[^,]*nonCreature[^,]*YouCtrl[^,]*")
                && sa.getParamOrDefault("Power", "").matches("[2-9]") && !sa.hasParam("RemoveAllAbilities");
    }

    /** It does that on entering, and there is something for it to turn into an attacker. */
    static boolean wantsCombat(final Player ai, final Card card) {
        for (final Trigger t : card.getTriggers()) {
            if (t.getMode() == TriggerType.ChangesZone && "Battlefield".equals(t.getParam("Destination"))
                    && t.getParamOrDefault("ValidCard", "").contains("Self") && t.ensureAbility() != null && makesAttackers(t.ensureAbility())) {
                return CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), t.ensureAbility().getParam("ValidCards"), ai, card, t.ensureAbility())
                        .anyMatch(c -> !c.isTapped() && !c.isSick());
            }
        }
        return false;
    }

    /** The ability does nothing, or nothing bad, when it is made to happen now. */
    private static boolean harmless(final Player ai, final SpellAbility sa) {
        if (sa.isKeyword(Keyword.EXPLOIT) || sa.isKeyword(Keyword.BACKUP)) {
            return true; // "you may sacrifice a creature"; a backup counter goes on the creature itself when nobody else is there
        }
        if (sa.getApi() == ApiType.Dig && !sa.usesTargeting() && sa.getParamOrDefault("Defined", "You").equals("You")) {
            return restIsHarmless(ai, sa); // Gilgamesh looks at six cards for Equipment, and nothing is there to attach yet
        }
        if (hitsOnlyOpponents(sa)) {
            return restIsHarmless(ai, sa); // Massacre Wurm against an empty board
        }
        if (sa.getApi() == ApiType.Draw && !sa.usesTargeting() && sa.getParamOrDefault("Defined", "You").equals("You") && !sa.hasParam("UnlessCost")) {
            return restIsHarmless(ai, sa); // Armorcraft Judge, Plagon: a card for each of something, and there is none of it
        }
        if (sa.getApi() == ApiType.GenericChoice && !sa.usesTargeting() && sa.getSubAbility() == null && onlyOffers(sa)) {
            return true; // K'un-Lun Warrior: "you may sacrifice an artifact or discard a card. If you do, draw a card"
        }
        if (sa.getApi() == ApiType.RepeatEach && "Krenko's Buzzcrusher".equals(sa.getHostCard().getName())) {
            return true; // one nonbasic land of each player, and the AI chooses "none" for its own
        }
        if (sa.getApi() == ApiType.ChangeZone && !sa.usesTargeting() && sa.getParamOrDefault("Origin", "").matches("Library|Sideboard")
                && sa.getParamOrDefault("Defined", "You").equals("You") && !sa.hasParam("DefinedPlayer")) {
            return restIsHarmless(ai, sa); // Yasharn: a search that finds nothing
        }
        if (sa.getApi() == ApiType.ChangeZone && !sa.usesTargeting() && sa.getParamOrDefault("Origin", "").matches("Hand,Graveyard|Graveyard,Hand|Graveyard")
                && "Battlefield".equals(sa.getParam("Destination")) && !sa.hasParam("DefinedPlayer")) {
            return restIsHarmless(ai, sa); // Danitha, Benalia's Hope: "you may put an Aura or Equipment onto the battlefield"
        }
        if (sa.getApi() == ApiType.AddOrRemoveCounter) {
            return true; // Quarry Hauler: one more or one less, as the AI likes, and mostly there are no counters
        }
        if (sa.getApi() == ApiType.MoveCounter && "Self".equals(sa.getParam("Defined"))) {
            return restIsHarmless(ai, sa); // Aetherborn Marauder
        }
        if (sa.getApi() == ApiType.MakeCard && !sa.usesTargeting() && sa.hasParam("Conjure")) {
            return restIsHarmless(ai, sa); // Outfitted Jouster
        }
        if (sa.getApi() == ApiType.AlterAttribute && "False".equals(sa.getParam("Activate")) && !sa.usesTargeting()) {
            return restIsHarmless(ai, sa); // Absolving Lammasu: "all suspected creatures are no longer suspected"
        }
        if (sa.getApi() == ApiType.Discard && "TgtChoose".equals(sa.getParam("Mode")) && !sa.usesTargeting() && !sa.hasParam("NumCards")
                && sa.getSubAbility() != null && sa.getSubAbility().getApi() == ApiType.Heist) {
            return true; // Impetuous Lootmonger: a card for a card
        }
        if (sa.getApi() == ApiType.PumpAll && sa.getParamOrDefault("KW", "").contains("power and toughness are switched")) {
            return restIsHarmless(ai, sa); // Mangled Soulrager, a 1/4 that wants it
        }
        if (sa.getApi() == ApiType.Pump && sa.getParamOrDefault("Defined", "").startsWith("TriggeredCard") && helpsItsTarget(sa)) {
            return restIsHarmless(ai, sa); // Alex Wilder
        }
        if (sa.getApi() == ApiType.Effect && !sa.usesTargeting() && sa.hasParam("Boon")) {
            return restIsHarmless(ai, sa);
        }
        if (sa.getApi() == ApiType.AnimateAll && !sa.usesTargeting() && !sa.hasParam("RemoveAllAbilities")
                && sa.getParamOrDefault("ValidCards", "").matches("([^,]*(YouCtrl|YouOwn)[^,]*,?)+")) {
            return restIsHarmless(ai, sa); // The Thanos-Copter: "each Vehicle you control becomes an artifact creature"
        }
        if (sa.getApi() == ApiType.UntapAll && sa.getParamOrDefault("ValidCards", "").matches("[^,]*YouCtrl[^,]*")) {
            return restIsHarmless(ai, sa); // Zacama: "untap all lands you control", and none was tapped yet when the AI looked
        }
        if (sa.getApi() == ApiType.Effect && !sa.usesTargeting() && sa.hasParam("StaticAbilities")
                && sa.getSVar(sa.getParam("StaticAbilities")).contains("AdjustLandPlays$")) {
            return restIsHarmless(ai, sa); // Azusa's Many Journeys: "you may play an additional land", and no land in hand
        }
        if (sa.getApi() == ApiType.Token && !sa.usesTargeting()) {
            // Threefold Thunderhulk: "create tokens equal to its power", which is 0 until its counters are on it
            return sa.getParamOrDefault("TokenOwner", "You").equals("You") && restIsHarmless(ai, sa);
        }
        if (!sa.usesTargeting()) {
            // Captain's Tutelage: "enchanted creature gains first strike until end of turn", and nothing is enchanted yet
            return sa.getApi() == ApiType.Pump && sa.getParamOrDefault("Defined", "").matches("Enchanted|Valid Creature\\.YouCtrl[^,]*") // God-Eternal Rhonas
                    && helpsItsTarget(sa) && restIsHarmless(ai, sa);
        }
        if (!sa.getTargetRestrictions().hasCandidates(sa)) {
            return sa.getMinTargets() > 0 || restIsHarmless(ai, sa); // without a target it leaves the stack
        }
        if (sa.getMinTargets() == 0) {
            return restIsHarmless(ai, sa);
        }
        if (sa.getTargetRestrictions().getAllCandidates(sa).stream()
                .allMatch(e -> e instanceof Card c ? c.getController().isOpponentOf(ai) : e instanceof Player p && p.isOpponentOf(ai))) {
            return !helpsItsTarget(sa) && restIsHarmless(ai, sa);
        }
        return helpsItsTarget(sa) && restIsHarmless(ai, sa);
    }

    private static boolean onlyOffers(final SpellAbility sa) {
        for (final String choice : sa.getParamOrDefault("Choices", "").split(",")) {
            final String what = sa.getSVar(choice);
            if (!what.contains("UnlessSwitched$ True") && !what.contains("DB$ UnlockDoor") && !what.matches("DB\\$ Token .*TokenOwner\\$ You.*") && !what.matches("DB\\$ ChangeZone .*Destination\\$ Hand.*")) {
                return false;
            }
        }
        return sa.hasParam("Choices");
    }

    private static boolean restIsHarmless(final Player ai, final SpellAbility sa) {
        final AbilitySub rest = sa.getSubAbility();
        if (rest == null) {
            return true;
        }
        sa.resetTargets();
        return SpellApiToAi.Converter.get(rest).chkDrawbackWithSubs(ai, rest).willingToPlay()
                || (rest.usesTargeting() && rest.getMinTargets() == 0 && restIsHarmless(ai, rest))
                || (followsUp(rest) && restIsHarmless(ai, rest));
    }

    /** It is only about what the part before it chose or moved, and that is nothing yet: "return the exiled card", "attach one of them". */
    private static boolean followsUp(final SpellAbility rest) {
        return rest.getApi() == ApiType.Cleanup
                || rest.getApi() == ApiType.Attach && rest.getParamOrDefault("Object", "").matches("ParentTarget|Targeted|Remembered.*")
                || (rest.getApi() == ApiType.DelayedTrigger || rest.getApi() == ApiType.ImmediateTrigger || rest.getApi() == ApiType.Effect)
                && (rest.getParamOrDefault("RememberObjects", "").matches("(Remembered|Targeted|ParentTarget).*")
                || rest.getParamOrDefault("ConditionDefined", "").startsWith("Remembered"));
    }

    private static boolean hitsOnlyOpponents(final SpellAbility sa) {
        if (sa.usesTargeting()) {
            return false;
        }
        final String whom = sa.getParamOrDefault("ValidCards", "");
        if (sa.getApi() == ApiType.PumpAll || sa.getApi() == ApiType.PutCounterAll || sa.getApi() == ApiType.DamageAll || sa.getApi() == ApiType.DestroyAll || sa.getApi() == ApiType.TapAll) {
            return whom.matches(".*(OppCtrl|YouDontCtrl).*") && !whom.contains("YouCtrl") && !whom.contains(",");
        }
        return (sa.getApi() == ApiType.LoseLife || sa.getApi() == ApiType.Discard || sa.getApi() == ApiType.Mill || sa.getApi() == ApiType.Sacrifice)
                && sa.getParamOrDefault("Defined", "").matches("(Player\\.)?Opponent");
    }

    private static boolean helpsItsTarget(final SpellAbility sa) {
        if (sa.isCurse()) {
            return false;
        }
        if (sa.getApi() == ApiType.Effect) {
            return sa.getParamOrDefault("ValidTgts", "").matches("[^,]*YouCtrl[^,]*"); // Long River Lurker: "can't be blocked this turn"
        }
        if (sa.getApi() == ApiType.Pump) {
            return !sa.getParamOrDefault("KW", "").matches(".*(doesn't untap|can't attack|can't block).*") && !sa.getParamOrDefault("NumAtt", "").startsWith("-") && !sa.getParamOrDefault("NumDef", "").startsWith("-");
        }
        if (sa.getApi() == ApiType.Animate) {
            if (sa.getParamOrDefault("ValidTgts", "").equals("Forest") && sa.getParamOrDefault("Power", "").matches("[3-9]")) {
                return true; // Awakener Druid: a 4/5 for as long as she stays
            }
            return (sa.hasParam("Triggers") || sa.hasParam("Keywords") || sa.hasParam("Abilities") && sa.getParamOrDefault("ValidTgts", "").contains("YouCtrl")) && !sa.hasParam("RemoveAllAbilities") && !sa.hasParam("Power");
        }
        return (sa.getApi() == ApiType.PutCounter || sa.getApi() == ApiType.MultiplyCounter)
                && "P1P1".equals(sa.getParam("CounterType"));
    }

    /** The body alone is worth the mana. */
    static boolean isGoodBody(final Card card) {
        return card.isCreature() && goodWithoutIt(card, null);
    }

    /** A creature with a body worth its mana, or a permanent that does something besides entering. */
    private static boolean goodWithoutIt(final Card card, final Trigger trigger) {
        final int cmc = card.getCMC();
        if (card.isCreature()) {
            int extras = 0; // Danitha: a 4/4 with first strike, vigilance and lifelink
            for (final Keyword k : List.of(Keyword.FIRST_STRIKE, Keyword.VIGILANCE, Keyword.LIFELINK, Keyword.TRAMPLE, Keyword.HASTE, Keyword.DEATHTOUCH)) {
                extras += card.hasKeyword(k) ? 1 : 0;
            }
            return card.getNetToughness() <= 0 || card.getNetPower() + card.getNetToughness() + (card.hasKeyword("Flying") ? 1 : 0) + extras / 2 >= 2 * cmc - 1;
        }
        if (card.isSaga()) {
            return trigger != null && trigger.ensureAbility() != null && (trigger.ensureAbility().usesTargeting() ? trigger.ensureAbility().getMinTargets() == 0 || helpsItsTarget(trigger.ensureAbility())
                    : hitsOnlyOpponents(trigger.ensureAbility())) && laterChaptersAreWorthIt(card, trigger);
        }
        if (card.isAura()) {
            // War Squeak: what the Aura gives for good is the card, "can't block this turn" is the extra
            return trigger != null && trigger.ensureAbility() != null && trigger.ensureAbility().getApi() == ApiType.Pump
                    && card.getStaticAbilities().anyMatch(st -> st.hasParam("AddPower") || st.hasParam("AddKeyword"));
        }
        if (trigger != null && trigger.ensureAbility() != null && takesSomethingAway(trigger.ensureAbility())) {
            // Grim Bauble: -2/-2 for one mana, which a later "sacrifice it: surveil 2" does not make up for
            return !card.getStaticAbilities().isEmpty()
                    || card.getTriggers().anyMatch(t -> t != trigger && !t.isChapter() && !"Battlefield".equals(t.getParam("Origin")))
                    || card.getSpellAbilities().anyMatch(a -> a.isActivatedAbility() && !ComputerUtilCost.isSacrificeSelfCost(a.getPayCosts()));
        }
        return !card.getStaticAbilities().isEmpty()
                || card.getTriggers().anyMatch(t -> t != trigger && !t.isChapter())
                || card.getSpellAbilities().anyMatch(SpellAbility::isActivatedAbility)
                || (trigger != null && !trigger.getParamOrDefault("ValidCard", "").equals("Card.Self"));
    }

    /** The first chapter is most of what a turn-one Saga is waiting for, but There and Back Again makes a 6/6 dragon in the end. */
    private static boolean laterChaptersAreWorthIt(final Card card, final Trigger first) {
        int worth = 0;
        for (final Trigger t : card.getTriggers()) {
            final SpellAbility sa = t == first || !t.isChapter() ? null : t.ensureAbility();
            if (sa == null) {
                continue;
            }
            if (returnsSomethingGood(card.getController(), sa)) {
                worth += 2; // The Eldest Reborn: the third chapter brings back the best creature of both graveyards
                continue;
            }
            worth += sa.getApi() == ApiType.Discard && sa.getParamOrDefault("Defined", "").matches("(Player\\.)?Opponent") ? 1 : 0;
            worth += sa.getApi() == ApiType.Token && sa.getParamOrDefault("TokenOwner", "You").equals("You")
                    || sa.getApi() == ApiType.ChangeZone && "Battlefield".equals(sa.getParam("Origin")) && !sa.usesTargeting() ? 2 // it comes back as a creature
                    : sa.getApi() == ApiType.Draw || sa.getApi() == ApiType.ChangeZone && "Library".equals(sa.getParam("Origin"))
                    && !sa.getParamOrDefault("Destination", "").equals("Library") || sa.getApi() == ApiType.DealDamage || sa.getApi() == ApiType.PutCounterAll ? 1 : 0;
        }
        return worth >= 2;
    }

    private static boolean returnsSomethingGood(final Player ai, final SpellAbility sa) {
        if (sa.getApi() != ApiType.ChangeZone || !"Graveyard".equals(sa.getParam("Origin")) || !"Battlefield".equals(sa.getParam("Destination")) || !sa.usesTargeting()) {
            return false;
        }
        sa.setActivatingPlayer(ai);
        return CardUtil.getValidCardsToTarget(sa).anyMatch(c -> Trade.value(c) >= 150);
    }

    /** A creature is still a creature. An enchantment that only exiles something is nothing at all without a target. */
    private static boolean manaToSpare(final Player ai, final SpellAbility cast, final Card card) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        return card.isCreature() && (ph.is(PhaseType.MAIN2, ai) || card.hasKeyword(Keyword.FLASH) && ph.is(PhaseType.END_OF_TURN) && ai.equals(ph.getNextTurn()))
                && ComputerUtilMana.getAvailableManaEstimate(ai) >= card.getCMC() + SPARE_MANA;
    }
}

package forge.ai.ability;

import forge.game.ability.ApiType;
import com.google.common.collect.Lists;
import forge.ai.*;
import forge.ai.simulation.FlickerLoopPlan;
import forge.game.GameActionUtil;
import forge.game.ability.AbilityUtils;
import forge.game.ability.effects.CharmEffect;
import forge.game.card.Card;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;
import forge.util.Aggregates;
import forge.util.MyRandom;
import forge.util.collect.FCollection;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class CharmAi extends SpellAbilityAi {
    @Override
    protected AiAbilityDecision checkApiLogic(Player ai, SpellAbility sa) {
        final Card source = sa.getHostCard();
        List<AbilitySub> choices = CharmEffect.makePossibleOptions(sa);

        final int num;
        final int min;
        if (sa.isEntwine()) {
            num = min = sa.getAdditionalAbilityList("Choices").size();
            if (choices.size() < num) {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }
        } else {
            num = AbilityUtils.calculateAmount(source, sa.getParamOrDefault("CharmNum", "1"), sa);
            min = sa.hasParam("MinCharmNum") ? AbilityUtils.calculateAmount(source, sa.getParam("MinCharmNum"), sa) : num;
        }

        if (sa.isSpell() && source.isInstant() && AiController.fixesCastVetoes(ai) && waitsForASpell(ai, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.AnotherTime);
        }

        boolean timingRight = sa.isTrigger(); //is there a reason to play the charm now?
        boolean choiceForOpp = !ai.equals(sa.getActivatingPlayer());

        // Reset the chosen list otherwise it will be locked in forever by earlier calls
        sa.setChosenList(null);
        sa.setSubAbility(null);
        List<AbilitySub> chosenList;

        if (choiceForOpp) {
            // This branch is for "An Opponent chooses" Charm spells from Alliances
            // Current just choose the first available spell, which seem generally less disastrous for the AI.
            chosenList = choices.subList(1, choices.size());
        } else if ("Triskaidekaphobia".equals(ComputerUtilAbility.getAbilitySourceName(sa))) {
            chosenList = chooseTriskaidekaphobia(choices, ai);
        } else if ("Final Showdown".equals(source.getName()) && choices.size() == 3 && AiController.fixesCastVetoes(ai)) {
            chosenList = finalShowdown(ai, sa, choices);
        } else if (num == 1 && min <= 1 && FlickerLoopPlan.untapGoal(ai, sa.getHostCard()) != null
                && untapMode(choices) != null) {
            // the flicker and copy loops: the creature untaps the big mana source, or the engine that copies it
            chosenList = Lists.newArrayList(untapMode(choices));
        } else {
            // only randomize if not all possible together
            if (num < choices.size()) {
                Collections.shuffle(choices, MyRandom.getRandom());
            }

            /*
             * The generic chooseOptionsAi uses canPlayAi() to determine good choices
             * which means most "bonus" effects like life-gain and random pumps will
             * usually not be chosen. This is designed to force the AI to only select
             * the best choice(s) since it does not actually know if it can pay for
             * "bonus" choices (eg. Entwine/Escalate).
             * chooseMultipleOptionsAi() uses "AILogic$Good" tags to manually identify
             * bonus choice(s) for the AI otherwise it might be too hard to ever fulfil
             * minimum choice requirements with canPlayAi() alone.
             */
            bestFirst(sa, choices, ai, num);
            chosenList = min > 1 ? chooseMultipleOptionsAi(sa, choices, ai, min)
                    : chooseOptionsAi(sa, choices, ai, timingRight, num, min);
        }

        if (chosenList.isEmpty()) {
            if (timingRight) {
                // Set minimum choices for triggers where chooseMultipleOptionsAi() returns null
                chosenList = chooseOptionsAi(sa, choices, ai, true, num, min);
                if (chosenList.isEmpty() && min != 0) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
            } else {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        if (num > 1 && !chosenList.isEmpty() && FlickerLoopPlan.untapGoal(ai, sa.getHostCard()) != null
                && untapMode(choices) != null
                && !chosenList.contains(untapMode(choices))) {
            // the flicker loop with several modes to choose: the number stays, the Untap mode takes the first place
            chosenList = new ArrayList<>(chosenList);
            chosenList.set(0, untapMode(choices));
        }

        // store the choices so they'll get reused
        sa.setChosenList(chosenList);

        if (choiceForOpp) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (sa.isSpell()) {
            // prebuild chain to improve cost calculation accuracy
            CharmEffect.chainAbilities(sa, chosenList);
        }

        if (chosenList.size() < num) {
            if (sa.isEntwine()) {
                return new AiAbilityDecision(0, AiPlayDecision.CostNotAcceptable);
            }
            // TODO return lower score since the SA wouldn't be used to its full effectiveness
        }

        return super.checkApiLogic(ai, sa);
    }

    /**
     * Final Showdown: "destroy all creatures" for five more, and two small modes for one more each. The AI cast it for the small
     * ones, in 16 of 18 games. It is for the sweep, with its own best creature kept, or to save a creature.
     */
    private List<AbilitySub> finalShowdown(final Player ai, final SpellAbility sa, final List<AbilitySub> choices) {
        final List<AbilitySub> chosen = Lists.newArrayList();
        AbilitySub sweep = null;
        AbilitySub keep = null;
        for (final AbilitySub mode : choices) {
            mode.setActivatingPlayer(ai);
            sweep = mode.getApi() == ApiType.DestroyAll ? mode : sweep;
            keep = mode.getApi() == ApiType.ChooseCard ? mode : keep;
        }
        if (sweep == null || keep == null) {
            return chosen;
        }
        final forge.game.phase.PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ai.getGame().getStack().isEmpty() || ph.is(forge.game.phase.PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            final forge.game.card.CardCollection lost = Threatened.among(ai, null, ai.getCreaturesInPlay());
            if (!lost.isEmpty() && Modes.worthSaving(ai, lost.getFirst()) && canPayForAdditionalMode(sa, chosen, keep, ai)) {
                chosen.add(keep);
            }
            return chosen;
        }
        if (!ph.is(forge.game.phase.PhaseType.MAIN1, ai) && !ph.is(forge.game.phase.PhaseType.MAIN2, ai)) {
            return chosen;
        }
        final Card mine = ComputerUtilCard.getBestCreatureAI(ai.getCreaturesInPlay());
        final List<AbilitySub> both = Lists.newArrayList(keep);
        final boolean spares = mine != null && canPayForAdditionalMode(sa, both, sweep, ai);
        final int gain = Modes.worth(ai, sweep) + 60 + (spares ? ComputerUtilCard.evaluateCreature(mine) * 4 / 5 : 0);
        if (gain > 110 && canPayForAdditionalMode(sa, chosen, sweep, ai)) {
            if (spares) {
                chosen.add(keep);
            }
            chosen.add(sweep);
        }
        return chosen;
    }

    /**
     * Cryptic Command, Three Steps Ahead, Sublime Epiphany, Archmage's Charm: an instant with "counter target spell" among its
     * modes is not for the AI's own main phase. What it can do there it can do at the end of the opponent's turn as well, when
     * there was nothing to counter.
     */
    private static boolean waitsForASpell(final Player ai, final SpellAbility sa) {
        final forge.game.phase.PhaseHandler ph = ai.getGame().getPhaseHandler();
        boolean under = false; // a cast trigger lies on top of their spell; once it is gone the spell can be countered
        if (!ai.getGame().getStack().isEmpty() && !ai.getGame().getStack().peekAbility().isSpell()) {
            for (final forge.game.spellability.SpellAbilityStackInstance si : ai.getGame().getStack()) {
                under |= si.getSpellAbility().isSpell() && ai.isOpponentOf(si.getActivatingPlayer());
            }
        }
        if (under && sa.getAdditionalAbilityList("Choices").stream().anyMatch(m -> m.getApi() == ApiType.Counter && "Spell".equals(m.getParam("TargetType")))) {
            return true;
        }
        return ai.getGame().getStack().isEmpty() && (ph.isPlayerTurn(ai) || !ph.getPhase().isAfter(forge.game.phase.PhaseType.COMBAT_DECLARE_ATTACKERS))
                && !ph.is(forge.game.phase.PhaseType.COMBAT_DECLARE_BLOCKERS) && ai.getCardsIn(forge.game.zone.ZoneType.Hand).size() <= ai.getMaxHandSize()
                && sa.getAdditionalAbilityList("Choices").stream().anyMatch(m -> m.getApi() == ApiType.Counter && "Spell".equals(m.getParam("TargetType"))
                        && "Card".equals(m.getParam("ValidTgts")));
    }

    /** The modes the AI would play now, the one worth most in front; the others stay behind them in the order they had. */
    private void bestFirst(final SpellAbility sa, final List<AbilitySub> choices, final Player ai, final int num) {
        if (!AiController.fixesCastVetoes(ai) || num >= choices.size() || sa.costHasManaX() || sa.hasParam("Pawprint")) {
            return;
        }
        final Map<AbilitySub, Integer> worth = new java.util.IdentityHashMap<>();
        int willing = 0;
        for (final AbilitySub mode : choices) {
            mode.setActivatingPlayer(ai);
            final boolean plays = SpellApiToAi.Converter.get(mode).canPlayWithSubs(ai, mode).willingToPlay() && canPayForAdditionalMode(sa, Lists.newArrayList(), mode, ai);
            willing += plays ? 1 : 0;
            worth.put(mode, plays ? Modes.worth(ai, mode) : Integer.MIN_VALUE);
        }
        if (willing < 2) {
            return;
        }
        if (AiController.DEBUG_CAST_AI) {
            final StringBuilder line = new StringBuilder("CastAiDebug: modes of " + sa.getHostCard().getName() + ":");
            for (final AbilitySub mode : choices) {
                line.append(worth.get(mode) == Integer.MIN_VALUE ? "" : " | " + worth.get(mode) + " " + mode.getApi() + " " + mode.getTargets());
            }
            System.out.println(line);
        }
        choices.sort(java.util.Comparator.comparing(worth::get, java.util.Comparator.reverseOrder()));
    }

    private static AbilitySub untapMode(final List<AbilitySub> choices) {
        for (final AbilitySub sub : choices) {
            if (sub.getApi() == forge.game.ability.ApiType.Untap) {
                return sub;
            }
        }
        return null;
    }

    private List<AbilitySub> chooseOptionsAi(SpellAbility sa, List<AbilitySub> choices, final Player ai, boolean isTrigger, int num, int min) {
        List<AbilitySub> chosen = Lists.newArrayList();
        AiController aic = (forge.ai.PlayerControllerAi.own(ai.getController())).getAi();

        // TODO the AI doesn't know how to effectively handle repeated choices from CanRepeatModes yet.
        final int pawprintLimit = sa.hasParam("Pawprint") ? AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("Pawprint"), sa) : 0;
        if (pawprintLimit > 0) {
            // try to pay for the more expensive subs first
            Collections.reverse(choices);
        }
        int pawprintAmount = 0;
        final boolean countsPawprints = pawprintLimit > 0 && AiController.fixesCastVetoes(ai);
        final List<AbilitySub> modes = Lists.newArrayList(choices);

        // First pass using standard canPlayAi() for good choices
        for (AbilitySub sub : choices) {
            handleDependentModes(sa, chosen, sub);
            sub.setActivatingPlayer(ai);
            // TODO instead of shuffling check all to sort by AiAbilityDecision rating
            if (SpellApiToAi.Converter.get(sub).canPlayWithSubs(ai, sub).willingToPlay() && canPayForAdditionalMode(sa, chosen, sub, ai)) {
                if (pawprintLimit > 0) {
                    int curPawprintAmount = AbilityUtils.calculateAmount(sub.getHostCard(), sub.getParamOrDefault("Pawprint", "0"), sub);
                    if (pawprintAmount + curPawprintAmount > pawprintLimit) {
                        continue;
                    }
                    pawprintAmount += curPawprintAmount;
                }
                chosen.add(sub);
                if (chosen.size() == num) {
                    // maximum choices reached
                    break;
                }
            }
        }
        if (isTrigger && chosen.size() < min) {
            // Second pass using doTrigger(false) to fulfill minimum choice
            choices.removeAll(chosen);
            for (AbilitySub sub : choices) {
                handleDependentModes(sa, chosen, sub);
                if (aic.doTrigger(sub, false)) {
                    chosen.add(sub);
                    if (chosen.size() == min) {
                        break;
                    }
                }
            }
            // Third pass using doTrigger(true) to force fill minimum choices
            if (chosen.size() < min) {
                choices.removeAll(chosen);
                for (AbilitySub sub : choices) {
                    handleDependentModes(sa, chosen, sub);
                    if (aic.doTrigger(sub, true)) {
                        chosen.add(sub);
                        if (chosen.size() == min) {
                            break;
                        }
                    }
                }
            }
        }
        if (!isTrigger && !chosen.isEmpty() && chosen.size() < num && min < num) {
            // Optional extra modes can be worth adding even when canPlaySa() is too strict for a standalone mode.
            choices.removeAll(chosen);
            for (AbilitySub sub : choices) {
                handleDependentModes(sa, chosen, sub);
                sub.setActivatingPlayer(ai);
                if (countsPawprints && pawprintAmount + pawprints(sub) > pawprintLimit) {
                    continue; // Season of Gathering: three modes for six, and it may only spend five
                }
                if (SpellApiToAi.Converter.get(sub).chkDrawbackWithSubs(ai, sub).willingToPlay()
                        && canPayForAdditionalMode(sa, chosen, sub, ai)) {
                    chosen.add(sub);
                    pawprintAmount += countsPawprints ? pawprints(sub) : 0;
                    if (chosen.size() == num) {
                        break;
                    }
                }
            }
        }
        if (countsPawprints && !chosen.isEmpty() && sa.hasParam("CanRepeatModes")) {
            for (final AbilitySub sub : modes) { // the more expensive ones first
                while (repeats(sub) && chosen.size() < num && pawprints(sub) > 0 && pawprintAmount + pawprints(sub) <= pawprintLimit
                        && (chosen.contains(sub) || SpellApiToAi.Converter.get(sub).chkDrawbackWithSubs(ai, sub).willingToPlay())) {
                    chosen.add(sub);
                    pawprintAmount += pawprints(sub);
                }
            }
        }
        if (chosen.size() < min) {
            // not enough choices
            chosen.clear();
        }
        sa.setSubAbility(null);
        return chosen;
    }

    private static int pawprints(final AbilitySub mode) {
        return AbilityUtils.calculateAmount(mode.getHostCard(), mode.getParamOrDefault("Pawprint", "0"), mode);
    }

    /** What is as good the second time: a card, a token, a counter. */
    private static boolean repeats(final AbilitySub mode) {
        return !mode.usesTargeting() && (mode.getApi() == ApiType.Draw || mode.getApi() == ApiType.Token
                || mode.getApi() == ApiType.PutCounter || mode.getApi() == ApiType.Dig);
    }

    private List<AbilitySub> chooseTriskaidekaphobia(List<AbilitySub> choices, final Player ai) {
        List<AbilitySub> chosenList = Lists.newArrayList();
        if (choices == null || choices.isEmpty()) { return chosenList; }

        AbilitySub gain = choices.get(0);
        AbilitySub lose = choices.get(1);
        FCollection<Player> opponents = ai.getOpponents();

        boolean oppTainted = false;
        boolean allyTainted = ai.isCardInPlay("Tainted Remedy");
        final int aiLife = ai.getLife(); 

        //Check if Opponent controls Tainted Remedy
        for (Player p : opponents) {
            if (p.isCardInPlay("Tainted Remedy")) {
                oppTainted = true;
                break;
            }
        }
        // if ai or ally of ai does control Tainted Remedy, prefer gain life instead of lose
        if (!allyTainted) {
            for (Player p : ai.getAllies()) {
                if (p.isCardInPlay("Tainted Remedy")) {
                    allyTainted = true;
                    break;
                }
            }
        }
        
        if (!ai.canLoseLife() || ai.cantLose()) {
            // ai can't lose life, or can't lose the game, don't think about others
            chosenList.add(allyTainted ? gain : lose);
        } else if (oppTainted || ai.getGame().isCardInPlay("Rain of Gore")) {
            // Rain of Gore does negate lifegain, so don't benefit the others
            // same for if a opponent does control Tainted Remedy
            // but if ai can't gain life, the effects are negated
            chosenList.add(ai.canGainLife() ? lose : gain);
        } else if (ai.getGame().isCardInPlay("Sulfuric Vortex")) {
            // no life gain, but extra life loss.
            if (aiLife >= 17)
                chosenList.add(lose);
            // try to prevent to get to 13 with extra lose
            else if (aiLife < 13 || ((aiLife - 13) % 2) == 1) {
                chosenList.add(gain);
            } else {
                chosenList.add(lose);
            }
        } else if (ai.canGainLife() && aiLife <= 5) {
            // critical Life try to gain more
            chosenList.add(gain);
        } else if (!ai.canGainLife() && aiLife == 14) {
            // ai can't gain life, but try to avoid falling to 13
            // but if a opponent does control Tainted Remedy its irrelevant
            chosenList.add(oppTainted ? lose : gain);
        } else if (allyTainted) {
            // Tainted Remedy negation logic, try gain instead of lose
            // because negation does turn it into lose for opponents
            boolean oppCritical = false;
            // an opponent is Critical = 14, and can't gain life, try to lose life instead
            // but only if ai doesn't kill itself with that.
            if (aiLife != 14) {
                for (Player p : opponents) {
                    if (p.getLife() == 14 && !p.canGainLife() && p.canLoseLife()) {
                        oppCritical = true;
                        break;
                    }
                }
            }
            chosenList.add(aiLife == 12 || oppCritical ? lose : gain);
        } else {
            // normal logic, try to gain life if its critical
            boolean oppCritical = false;
            // an opponent is Critical = 12, and can gain life, try to gain life instead
            // but only if ai doesn't kill itself with that.
            if (aiLife != 12) {
                for (Player p : opponents) {
                    if (p.getLife() == 12 && p.canGainLife()) {
                        oppCritical = true;
                        break;
                    }
                }
            }
            chosenList.add(aiLife == 14 || aiLife <= 10 || oppCritical ? gain : lose);
        }
        return chosenList;
    }

    // Choice selection for charms that require multiple choices (e.g. Cryptic Command)
    private List<AbilitySub> chooseMultipleOptionsAi(SpellAbility sa, List<AbilitySub> choices, final Player ai, int min) {
        AbilitySub goodChoice = null;
        List<AbilitySub> chosen = Lists.newArrayList();
        AiController aic = (forge.ai.PlayerControllerAi.own(ai.getController())).getAi();
        for (AbilitySub sub : choices) {
            handleDependentModes(sa, chosen, sub);
            sub.setActivatingPlayer(ai);
            // Assign generic good choice to fill up choices if necessary 
            if ("Good".equals(sub.getParam("AILogic")) && aic.doTrigger(sub, false)) {
                goodChoice = sub;
            } else if (SpellApiToAi.Converter.get(sub).canPlayWithSubs(ai, sub).willingToPlay()) {
                chosen.add(sub);
                if (chosen.size() == min) {
                    break; // enough choices
                }
            }
        }
        // Add generic good choice if one more choice is needed
        if (chosen.size() == min - 1 && goodChoice != null) {
            chosen.add(0, goodChoice);  // hack to make Dromoka's Command fight targets work
        }
        // "Choose three. You may choose the same mode more than once." Each mode was only ever
        // picked once, so Mystic Confluence was cast only when a spell to counter, a creature to
        // bounce and a reason to draw all lined up at the same moment (16 games of 360) and
        // refused everywhere else -- the end-of-turn draw three, or counter and draw two. Fill
        // the missing picks by repeating an untargeted mode that is acceptable as a rider (draw,
        // tokens, life, proliferate); a repeated targeted mode would only hit the same target.
        if (chosen.size() < min && !chosen.isEmpty() && sa.hasParam("CanRepeatModes")
                && AiController.fixesCastVetoes(ai)) {
            AbilitySub filler = null;
            for (AbilitySub sub : choices) {
                sub.setActivatingPlayer(ai);
                if (!sub.usesTargeting() && SpellApiToAi.Converter.get(sub).chkDrawbackWithSubs(ai, sub).willingToPlay()) {
                    filler = sub;
                    break;
                }
            }
            while (filler != null && chosen.size() < min) {
                chosen.add(filler);
            }
        }
        if (chosen.size() != min) {
            chosen.clear();
        }
        sa.setSubAbility(null);
        return chosen;
    }

    private void handleDependentModes(SpellAbility sa, List<AbilitySub> chosen, AbilitySub sub) {
        // ensure once one mode found a viable X others reuse it to avoid screwing up
        if (chosen.isEmpty() && sa.costHasManaX()) {
            sa.setXManaCostPaid(null);
        }
        // support "Each mode must target a different..."
        if (!chosen.isEmpty() && sub.hasParam("TargetUnique")) {
            sa.setSubAbility(null);
            CharmEffect.chainAbilities(sa, chosen);
            sa.appendSubAbility(sub);
        }
    }

    private boolean canPayForAdditionalMode(SpellAbility sa, List<AbilitySub> chosen, AbilitySub sub, Player ai) {
        Card source = sa.getHostCard();
        if (!source.hasKeyword(Keyword.ESCALATE) && !source.hasKeyword(Keyword.SPREE) && !source.hasKeyword(Keyword.TIERED)) {
            return true;
        }
        try {
            List<AbilitySub> testModes = Lists.newArrayList(chosen);
            testModes.add(sub);
            sa.setSubAbility(null);
            CharmEffect.chainAbilities(sa, testModes);
            return ComputerUtilCost.canPayCost(sa, ai, false);
        } finally {
            sa.setSubAbility(null);
        }
    }

    @Override
    public Player chooseSinglePlayer(Player ai, SpellAbility sa, Iterable<Player> opponents, Map<String, Object> params) {
        return Aggregates.random(opponents);
    }

    @Override
    public List<OptionalCostValue> chooseOptionalCosts(Player payer, SpellAbility chosen, List<OptionalCostValue> optionalCostValues) {
        List<OptionalCostValue> chosenCosts = super.chooseOptionalCosts(payer, chosen, optionalCostValues);

        Optional<OptionalCostValue> entwine = chosenCosts.stream().filter(c -> c.getType() == OptionalCost.Entwine).findFirst();
        if (entwine.isPresent()) {
            SpellAbility entwined = GameActionUtil.addOptionalCosts(chosen, chosenCosts);
            if (!checkApiLogic(payer, entwined).willingToPlay()) {
                chosenCosts.remove(entwine.get());
            }
        }

        return chosenCosts;
    }

    @Override
    public AiAbilityDecision chkDrawbackWithSubs(Player aiPlayer, AbilitySub ab) {
        // choices were already targeted
        if (ab.getRootAbility().getChosenList() != null) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return super.chkDrawbackWithSubs(aiPlayer, ab);
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(final Player aiPlayer, final SpellAbility sa, final boolean mandatory) {
        // trying to retarget a copy, so leave the modes alone
        if (sa.isCopied()) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return super.doTriggerNoCost(aiPlayer, sa, mandatory);
    }

}

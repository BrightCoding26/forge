package forge.ai;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

import java.util.ArrayList;
import java.util.List;

/**
 * Another player's turn, played by the AI that controls them (Mindslaver, Emrakul, Secret of Bloodbending).
 *
 * Forge gave the controlled player an ordinary AI, which then played the turn as well as it could for its victim, so
 * controlling an opponent did nothing at all. Here the turn is wasted: no lands, no spells, and an attack only with
 * the creatures that one of the controller's untapped creatures will kill without dying.
 */
public final class ControlledTurn extends PlayerControllerAi {
    private final Player master;

    ControlledTurn(final Game game, final Player victim, final LobbyPlayerAi lobby, final Player master) {
        super(game, victim, lobby);
        this.master = master;
    }

    @Override
    public List<SpellAbility> chooseSpellAbilityToPlay() {
        return null; // "I pass": an empty list would be asked about again and again
    }

    @Override
    public void declareAttackers(final Player attacker, final Combat combat) {
        for (final Card[] pair : badAttacks(attacker, master)) {
            combat.addAttacker(pair[0], master);
        }
        if (!CombatUtil.validateAttackers(combat)) { // something must attack, or may not
            combat.clearAttackers();
            super.declareAttackers(attacker, combat);
        }
    }

    /** Pairs of a creature of the victim and the creature of the controller that eats it. */
    public static List<Card[]> badAttacks(final Player victim, final Player master) {
        final List<Card[]> out = new ArrayList<>();
        final CardCollection attackers = new CardCollection(victim.getCreaturesInPlay());
        ComputerUtilCard.sortByEvaluateCreature(attackers);
        final CardCollection blockers = CardLists.filter(master.getCreaturesInPlay(), c -> c.isUntapped() && CombatUtil.canBlock(c));
        for (final Card a : attackers) {
            if (a.hasKeyword(Keyword.FIRST_STRIKE) || a.hasKeyword(Keyword.DOUBLE_STRIKE) || a.hasKeyword(Keyword.DEATHTOUCH)
                    || a.hasKeyword(Keyword.TRAMPLE) || a.hasKeyword(Keyword.INDESTRUCTIBLE) || a.isPlaneswalker()) {
                continue;
            }
            for (final Card b : blockers) {
                if (CombatUtil.canBlock(a, b) && b.getNetCombatDamage() >= ComputerUtilCombat.getDamageToKill(a, false)
                        && a.getNetCombatDamage() < ComputerUtilCombat.getDamageToKill(b, false)) {
                    out.add(new Card[] {a, b});
                    blockers.remove(b);
                    break;
                }
            }
        }
        out.removeIf(pair -> !CombatUtil.canAttack(pair[0], master));
        return out;
    }
}

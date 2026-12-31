package forge.ai;

import java.util.Set;

import forge.LobbyPlayer;
import forge.game.Game;
import forge.game.player.IGameEntitiesFactory;
import forge.game.player.Player;
import forge.game.player.PlayerController;
import org.tinylog.Logger;

public class LobbyPlayerAi extends LobbyPlayer implements IGameEntitiesFactory {

    private String aiProfile = "";
    private boolean rotateProfileEachGame;
    private AIOption option;
    private boolean playUnsupportedCards;
    private Boolean flatMonteCarlo;
    private boolean fixCastVetoes;

    public LobbyPlayerAi(String name, Set<AIOption> options) {
        super(name);
        if (options != null && !options.isEmpty()) {
            option = options.iterator().next();
        }
    }

    /**
     * Choose the look-ahead AI after construction.
     *
     * The constructor is the only other way in, and the headless `sim` entry point builds
     * its players through GamePlayerUtil.createAiPlayer overloads that pass no options at
     * all -- so the simulation AI was unreachable from batch simulation. Setting it here
     * instead of adding another createAiPlayer overload keeps the RNG untouched: those
     * overloads draw a random sleeve index from MyRandom, and changing which one is called
     * would shift every seeded game.
     */
    public void setAiOption(AIOption option) {
        this.option = option;
    }

    /** Let this AI cast cards marked AI:RemoveDeck:All. See AiController#setPlayUnsupportedCards. */
    public void setPlayUnsupportedCards(boolean value) {
        this.playUnsupportedCards = value;
    }

    /** Let this AI alone look ahead (Flat Monte Carlo), whatever the match says; null leaves it to the match. */
    public void setFlatMonteCarlo(Boolean value) {
        this.flatMonteCarlo = value;
    }

    /** Correct the AI checks that veto a cast wrongly. See AiController#setFixCastVetoes. */
    public void setFixCastVetoes(boolean value) {
        this.fixCastVetoes = value;
    }

    public void setAiProfile(String profileName) {
        Logger.debug("[AI Preferences] " + name + " using profile " + profileName);
        aiProfile = profileName;
    }
    public String getAiProfile() {
        return aiProfile;
    }

    public void setRotateProfileEachGame(boolean rotateProfileEachGame) {
        this.rotateProfileEachGame = rotateProfileEachGame;
    }

    private PlayerControllerAi createControllerFor(Player ai) {
        PlayerControllerAi result = new PlayerControllerAi(ai.getGame(), ai, this);
        result.getAi().setUseSimulation(option);
        result.getAi().setPlayUnsupportedCards(playUnsupportedCards);
        result.getAi().setFixCastVetoes(fixCastVetoes);
        if (flatMonteCarlo != null) {
            result.getAi().setFlatMonteCarloOverride(flatMonteCarlo);
        }
        return result;
    }

    @Override
    public PlayerController createMindSlaveController(Player master, Player slave) {
        if (fixCastVetoes && slave.isOpponentOf(master)) {
            final PlayerControllerAi wasted = new ControlledTurn(slave.getGame(), slave, this, master);
            wasted.getAi().setPlayUnsupportedCards(playUnsupportedCards);
            wasted.getAi().setFixCastVetoes(true);
            return wasted;
        }
        return createControllerFor(slave);
    }

    @Override
    public Player createIngamePlayer(Game game, final int id) {
        Player ai = new Player(getName(), game, id);
        ai.setFirstController(createControllerFor(ai));

        if (rotateProfileEachGame) {
            setAiProfile(AiProfileUtil.getRandomProfile());
        }
        return ai;
    }

    @Override
    public void hear(LobbyPlayer player, String message) { /* Local AI is deaf. */ }
}
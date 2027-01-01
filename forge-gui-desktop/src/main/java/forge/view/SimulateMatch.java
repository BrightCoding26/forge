package forge.view;

import forge.util.AITimeoutTracker;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import java.io.File;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.commons.lang3.time.StopWatch;

import forge.LobbyPlayer;
import forge.ai.AIOption;
import forge.ai.AiProfileUtil;
import forge.ai.LobbyPlayerAi;
import forge.ai.PlayerControllerAi;
import forge.ai.simulation.FlatMonteCarloStats;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.deck.io.DeckSerializer;
import forge.game.Game;
import forge.game.GameEndReason;
import forge.game.GameLogEntry;
import forge.game.GameLogEntryType;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.CardCollectionView;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.zone.ZoneType;
import forge.gamemodes.tournament.system.AbstractTournament;
import forge.gamemodes.tournament.system.TournamentBracket;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.gamemodes.tournament.system.TournamentPlayer;
import forge.gamemodes.tournament.system.TournamentRoundRobin;
import forge.gamemodes.tournament.system.TournamentSwiss;
import forge.localinstance.properties.ForgeConstants;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.util.Lang;
import forge.util.MyRandom;
import forge.util.TextUtil;
import forge.util.WordUtil;
import forge.util.storage.IStorage;

public class SimulateMatch {
    // -simtrack (or -simplant): the first deck's card whose final zone is printed after each game.
    private static String trackedCard = null;
    /** Set by -mc: null leaves the game default (off, as the GUI's preference is only applied by HostedMatch). */
    private static Boolean flatMonteCarlo = null;
    private static Boolean flatMonteCarloMax = null;

    // Printed on a line of its own when -simserver has finished a batch.
    private static final String BATCH_DONE = "=== SIM BATCH DONE";

    public static void simulate(String[] args) {
        FModel.initialize(null, null);

        System.out.println("Simulation mode");
        if (args.length == 2 && "-simserver".equals(args[1])) {
            serve();
        } else {
            simulateOnce(args);
        }
    }

    /**
     * "sim -simserver" stays open and plays one batch of games per line of standard input. A line holds the arguments
     * of an ordinary run, separated by tabs and without the leading "sim". Starting up takes longer than playing a
     * game or two, and a warm JVM plays faster, so a caller with many small batches gains a lot from this.
     *
     * It ends when standard input closes, so it never outlives the program that started it. An exception that would
     * have ended an ordinary run ends this one too.
     */
    private static void serve() {
        try (java.io.BufferedReader in = new java.io.BufferedReader(
                new java.io.InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8))) {
            for (String line = in.readLine(); line != null; line = in.readLine()) {
                simulateOnce(("sim\t" + line).split("\t"));
                System.out.println(BATCH_DONE);
                System.out.flush();
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static void simulateOnce(String[] args) {
        if (args.length < 4) {
            argumentHelp();
            return;
        }

        final Map<String, List<String>> params = new HashMap<>();
        List<String> options = null;

        for (int i = 1; i < args.length; i++) {
            // "sim" is in the 0th slot
            final String a = args[i];

            if (a.charAt(0) == '-') {
                if (a.length() < 2) {
                    System.err.println("Error at argument " + a);
                    argumentHelp();
                    return;
                }

                options = new ArrayList<>();
                params.put(a.substring(1), options);
            } else if (options != null) {
                options.add(a);
            } else {
                System.err.println("Illegal parameter usage");
                return;
            }
        }

        String deckDir = null;
        if (params.containsKey("D")) {
            deckDir = params.get("D").get(0);
        }

        int nGames = 1;
        if (params.containsKey("n")) {
            // Number of games should only be a single string
            nGames = Integer.parseInt(params.get("n").get(0));
        }

        int matchSize = 0;
        if (params.containsKey("m")) {
            // Match size ("best of X games")
            matchSize = Integer.parseInt(params.get("m").get(0));
        }

        boolean outputGamelog = !params.containsKey("q");

        // Forge runs every -n game inside one Match, so from game 2 on the *loser* of the
        // previous game takes the first turn. That makes games dependent on each other and
        // pulls win rates toward parity. -alt instead alternates the starting seat strictly,
        // which both restores independence and balances play/draw exactly.
        boolean alternateStart = params.containsKey("alt");

        // -s seeds the RNG once for the whole run, so game N begins wherever the previous
        // N-1 games happened to leave the stream. Two runs of *different* decks therefore
        // diverge immediately, which defeats common-random-number pairing: measured over
        // 150 paired games, the opponent drew a matching opening hand only 75% of the time
        // and the pairing produced no variance reduction at all.
        //
        // -pgs reseeds before every game from seed+gameIndex, so game N starts from an
        // identical RNG state in both arms of a comparison. Games stay independent of one
        // another, and each becomes individually reproducible.
        boolean perGameSeed = params.containsKey("pgs");

        // Forge ships two AIs. The default is a heuristic cascade; forge.ai.simulation
        // holds a look-ahead picker that copies the game state, plays each candidate
        // ability into the copy and scores the result. Only the GUI could ever switch it
        // on -- every createAiPlayer overload the sim entry point uses passes no AIOption,
        // so batch simulation has always run the heuristic AI whatever else it was told.
        //
        // That matters most for the deck types Forge's own documentation calls its weak
        // ones. Holding mana for an answer, or casting draw at end of turn, are plays the
        // heuristic cascade cannot represent and a look-ahead evaluator can.
        //
        // It is not free: every decision copies and replays the game. Measure before
        // trusting it on a budget.
        boolean fullSimulationAi = params.containsKey("simai");

        // Let the AI cast cards marked AI:RemoveDeck:All instead of skipping them entirely.
        //
        // The annotation is mostly a deckbuilding hint, but AiController also applies it when
        // choosing what to play, so such a card in a supplied decklist is never cast at all --
        // 321 of them are Brawl-legal on Arena, including all ten Signets. Off by default
        // because those cards are annotated for a reason; turn it on to measure whether the
        // ban is earning its keep for a given deck.
        boolean playUnsupportedCards = params.containsKey("simunsupported");

        // Correct the AI checks that veto a spell on an evaluation made with inputs that do
        // not exist yet, so the card is never cast -- see AiController#setFixCastVetoes. Off
        // by default so that runs made without it can be reproduced.
        boolean fixCastVetoes = params.containsKey("simvetofix");

        // Pairing aids for comparing two versions of the first deck over shared seeds. All
        // three are off by default, and none draws from the game's random stream.
        //
        // -simslotorder builds each deck's library in the order its .dck file lists the cards,
        // not in the deck's hash order. Swapping one card then leaves every other card at the
        // same index before the shuffle, so the two versions deal the same library apart from
        // that card, and a game in which it is never drawn plays out the same in both.
        //
        // -simplant <card> moves that card of the first deck, once mulligans are done, to a
        // depth drawn uniformly from the top -simplantdepth (default 30) cards of its library,
        // using a generator seeded from the game's seed. Most games never draw a given card,
        // and those games say nothing about it; planting makes it reachable in nearly every
        // game. -simplantmix <p> (default 1) plants in the top only in that share of games and
        // anywhere in the library, as a fair shuffle would, in the rest: with p below 1 every
        // depth keeps a known, nonzero chance, so reweighting by depth is exactly unbiased
        // even for a game that reaches deep or shuffles. The "Plant:" line says where it went.
        //
        // -simlogtop <n> prints the first deck's kept hand and the top n cards of its library
        // once mulligans are done.
        //
        // -simtrack <card> prints, after each game, the zone that card of the first deck ended
        // in. Still in the library means it was never drawn, which is the game a one-card swap
        // should replay exactly. -simplant tracks its card too.
        //
        // -simtwins <deck files> names other versions of the first deck. Each game is played with
        // the first deck as always, and the "Twins:" line before its result lists, counted from 1,
        // the versions that would have played this same game: none of the cards they swap was seen,
        // nor asked anything it would have answered differently (see LibraryWatch). Their results
        // need not be played. It needs -pgs, -alt and -simslotorder, and does not change any game.
        //
        // -simgames <numbers> plays only those games of the batch, counted from 0; each is the
        // game a full batch would have played at that place.
        boolean slotOrder = params.containsKey("simslotorder");
        String plantCard = params.containsKey("simplant") ? String.join(" ", params.get("simplant")) : null;
        int plantDepth = params.containsKey("simplantdepth") ? Integer.parseInt(params.get("simplantdepth").get(0)) : 30;
        double plantMix = params.containsKey("simplantmix") ? Double.parseDouble(params.get("simplantmix").get(0)) : 1.0;
        int logTop = params.containsKey("simlogtop") ? Integer.parseInt(params.get("simlogtop").get(0)) : 0;
        List<String> twinDecks = params.get("simtwins");
        if (twinDecks != null && !(slotOrder && perGameSeed && alternateStart)) {
            System.out.println("-simtwins needs -simslotorder, -pgs and -alt");
            return;
        }
        if (params.containsKey("simgames") && !(perGameSeed && alternateStart)) {
            System.out.println("-simgames needs -pgs and -alt"); // or a game would depend on the ones before it
            return;
        }
        Set<Integer> onlyGames = null;
        if (params.containsKey("simgames")) {
            onlyGames = new HashSet<>();
            for (String game : params.get("simgames")) {
                onlyGames.add(Integer.parseInt(game));
            }
        }
        RegisteredPlayer firstDeck = null;
        List<List<PaperCard>> twins = null;
        List<List<PaperCard>> twinsInFirstGame = null;
        trackedCard = plantCard != null ? plantCard
                : params.containsKey("simtrack") ? String.join(" ", params.get("simtrack")) : null;
        // Flat Monte Carlo is a match preference that only the GUI applies (HostedMatch); without this switch a
        // simulation always runs the plain heuristic AI, whatever the preference says.
        flatMonteCarlo = null;
        flatMonteCarloMax = null;
        int lookAheadSeat = 0; // only this player looks ahead, to measure what it is worth against the same AI without
        if (params.containsKey("mc")) {
            final List<String> mcValues = params.get("mc");
            final String mcValue = mcValues.isEmpty() ? "on" : mcValues.get(0);
            if ("on".equalsIgnoreCase(mcValue) || "true".equalsIgnoreCase(mcValue)) {
                flatMonteCarlo = Boolean.TRUE;
            } else if ("max".equalsIgnoreCase(mcValue)) {
                flatMonteCarlo = Boolean.TRUE;
                flatMonteCarloMax = Boolean.TRUE; // the strength a desktop match gets automatically
            } else if ("off".equalsIgnoreCase(mcValue) || "false".equalsIgnoreCase(mcValue)) {
                flatMonteCarlo = Boolean.FALSE;
            } else if (mcValue.matches("(?i)seat\\d")) {
                lookAheadSeat = Integer.parseInt(mcValue.substring(4));
            } else {
                System.out.println("Unknown value for -mc (use on, max, off, seat1 or seat2): " + mcValue);
                return;
            }
        }
        FlatMonteCarloStats.reset();
        final int oldAiSeat = params.containsKey("simoldai") ? Integer.parseInt(params.get("simoldai").get(0).substring(4)) : 0;
        if (oldAiSeat > 0) {
            forge.aiold.AiProfileUtil.loadAllProfiles(forge.localinstance.properties.ForgeConstants.AI_PROFILE_DIR);
        }

        Long seed = null;
        if (params.containsKey("s")) {
            seed = Long.parseLong(params.get("s").get(0));
            MyRandom.setRandom(new Random(seed));
        }

        GameType type = GameType.Constructed;
        if (params.containsKey("f")) {
            type = GameType.valueOf(WordUtil.capitalize(params.get("f").get(0)));
        }

        if ((twinDecks != null || onlyGames != null) && type.isSideboardingAllowed()) {
            System.out.println("-simtwins and -simgames need a format without sideboarding between games");
            return;
        }

        GameRules rules = new GameRules(type);
        rules.setAppliedVariants(EnumSet.of(type));

        if (matchSize != 0) {
            rules.setGamesPerMatch(matchSize);
        }

        if (params.containsKey("t")) {
            simulateTournament(params, rules, outputGamelog);
            System.out.flush();
            return;
        }

        List<RegisteredPlayer> pp = new ArrayList<>();
        StringBuilder sb = new StringBuilder();

        int i = 1;

        // Optional AI profile per player, in the same order as the decks. Lets a run pit one set of
        // AI settings against another, which is the only way to tell from the results whether an AI
        // change actually helped.
        List<String> aiProfiles = params.get("a");
        if (aiProfiles != null) {
            for (String profile : aiProfiles) {
                if (!AiProfileUtil.getProfilesDisplayList().contains(profile)) {
                    System.out.println(TextUtil.concatNoSpace("Unknown AI profile - ", profile,
                            ". Available profiles: ", String.join(", ", AiProfileUtil.getProfilesDisplayList())));
                    return;
                }
            }
        }

        if (params.containsKey("d")) {
            // Commander-style formats set starting life from the player count.
            final int playerCount = params.get("d").size();
            for (String deck : params.get("d")) {
                Deck d = deckFromCommandLineParameter(deck, type, deckDir);
                if (d == null) {
                    System.out.println(TextUtil.concatNoSpace("Could not load deck - ", deck, ", match cannot start"));
                    return;
                }
                if (i > 1) {
                    sb.append(" vs ");
                }
                String profile = aiProfiles != null && aiProfiles.size() >= i ? aiProfiles.get(i - 1) : "";
                String name = TextUtil.concatNoSpace("Ai(", String.valueOf(i), ")-", d.getName());
                sb.append(name);
                if (!profile.isEmpty()) {
                    sb.append(" [").append(profile).append("]");
                }

                RegisteredPlayer rp;

                if (type.equals(GameType.Commander)) {
                    rp = RegisteredPlayer.forCommander(d);
                } else if (type.getDeckFormat().hasCommander()) {
                    // Brawl, ArenaBrawl, Oathbreaker and TinyLeaders all need their
                    // commander moved to the command zone and their own starting life.
                    // Without this they start at 20 with an empty command zone.
                    rp = RegisteredPlayer.forVariants(playerCount, EnumSet.of(type), d,
                            null, false, null, null);
                } else {
                    rp = new RegisteredPlayer(d);
                }
                if (slotOrder) {
                    File deckFile = deckFileFromCommandLineParameter(deck, type, deckDir);
                    if (deckFile == null) {
                        System.out.println(TextUtil.concatNoSpace("-simslotorder needs a deck file - ", deck));
                        return;
                    }
                    rp.setLibraryOrder(readMainOrder(deckFile));
                }
                if (i == 1) {
                    firstDeck = rp;
                    rp.setLogTop(logTop);
                    if (twinDecks != null) {
                        twins = new ArrayList<>();
                        twinsInFirstGame = new ArrayList<>();
                        for (String twin : twinDecks) {
                            Deck other = deckFromCommandLineParameter(twin, type, deckDir);
                            File otherFile = deckFileFromCommandLineParameter(twin, type, deckDir);
                            if (other == null || otherFile == null) {
                                System.out.println(TextUtil.concatNoSpace("Could not load deck - ", twin, ", match cannot start"));
                                return;
                            }
                            List<PaperCard> bySlot = sameOutsideMain(d, other) ? Match.bySlot(other.getMain(), readMainOrder(otherFile)) : null;
                            twins.add(bySlot);
                            // The AI settles how eagerly it attacks from the whole deck list, but only in the first game of a batch.
                            twinsInFirstGame.add(PlayerControllerAi.isNonAggroDeck(d) == PlayerControllerAi.isNonAggroDeck(other) ? bySlot : null);
                        }
                    }
                }
                LobbyPlayer lobbyPlayer = GamePlayerUtil.createAiPlayer(name, i - 1, profile);
                if (i == oldAiSeat) {
                    final forge.aiold.LobbyPlayerAi old = new forge.aiold.LobbyPlayerAi(name, null);
                    old.setAiProfile(profile);
                    old.setAvatarIndex(i - 1);
                    old.setPlayUnsupportedCards(playUnsupportedCards);
                    old.setFixCastVetoes(fixCastVetoes);
                    lobbyPlayer = old;
                    System.out.println("Seat " + i + " is played by the old AI.");
                }
                if (lobbyPlayer instanceof LobbyPlayerAi) {
                    // Set after construction rather than passing options in: the overloads
                    // that take an AIOption also draw a random sleeve index, and switching
                    // to one would shift the RNG stream and every seeded game with it.
                    if (fullSimulationAi) {
                        ((LobbyPlayerAi) lobbyPlayer).setAiOption(AIOption.USE_FULL_SIMULATION);
                    }
                    if (playUnsupportedCards) {
                        ((LobbyPlayerAi) lobbyPlayer).setPlayUnsupportedCards(true);
                    }
                    if (fixCastVetoes) {
                        ((LobbyPlayerAi) lobbyPlayer).setFixCastVetoes(true);
                    }
                    if (lookAheadSeat > 0) {
                        ((LobbyPlayerAi) lobbyPlayer).setFlatMonteCarlo(i == lookAheadSeat);
                    }
                }
                rp.setPlayer(lobbyPlayer);
                pp.add(rp);
                i++;
            }
        }

        if (params.containsKey("c")) {
            rules.setSimTimeout(Integer.parseInt(params.get("c").get(0)));
        }

        sb.append(" - ").append(Lang.nounWithNumeral(nGames, "game")).append(" of ").append(type);
        if (seed != null) {
            sb.append(" seed ").append(seed);
        }

        System.out.println(sb);

        Match mc = new Match(rules, pp, "Test");

        if (matchSize != 0) {
            int iGame = 0;
            while (!mc.isMatchOver() && iGame < maxGames(mc)) {
                // play games until the match ends
                simulateSingleMatch(mc, iGame, outputGamelog);
                iGame++;
            }
        } else {
            for (int iGame = 0; iGame < nGames; iGame++) {
                if (onlyGames != null && !onlyGames.contains(iGame)) {
                    continue;
                }
                if (alternateStart) {
                    rules.setForcedFirstPlayerIndex(iGame % pp.size());
                }
                if (perGameSeed && seed != null) {
                    MyRandom.setRandom(new Random(seed + iGame));
                }
                if (plantCard != null && firstDeck != null) {
                    Random plantRng = plantRandom(seed, iGame);
                    if (plantRng.nextDouble() < plantMix) {
                        firstDeck.setPlant(plantCard, plantRng.nextInt(Math.max(1, plantDepth)), -1);
                    } else {
                        firstDeck.setPlant(plantCard, -1, plantRng.nextDouble());
                    }
                }
                if (twins != null) {
                    firstDeck.setTwins(iGame == 0 ? twinsInFirstGame : twins);
                }
                mc.setLaterGame(iGame > 0);
                simulateSingleMatch(mc, iGame, outputGamelog);
            }
        }

        if (Boolean.TRUE.equals(flatMonteCarlo)) {
            System.out.println(FlatMonteCarloStats.summary());
        }
        System.out.flush();
    }

    /** Whether two decks agree on everything but their main deck: only then can one stand in for the other. */
    private static boolean sameOutsideMain(final Deck a, final Deck b) {
        for (DeckSection section : DeckSection.values()) {
            if (section != DeckSection.Main && !cardCounts(a, section).equals(cardCounts(b, section))) {
                return false;
            }
        }
        return a.getKeyCards().equals(b.getKeyCards());
    }

    private static Map<PaperCard, Integer> cardCounts(final Deck deck, final DeckSection section) {
        final Map<PaperCard, Integer> out = new HashMap<>();
        if (deck.has(section)) {
            for (Map.Entry<PaperCard, Integer> e : deck.get(section)) {
                out.merge(e.getKey(), e.getValue(), Integer::sum);
            }
        }
        return out;
    }

    /** Drawn games don't count towards the match, so one that keeps drawing has to stop. Without draws a match always ends sooner. */
    private static int maxGames(final Match match) {
        return match.getPlayers().size() * match.getRules().getGamesPerMatch();
    }

    /** The match's winner, or if it stopped early the player with the most wins, drawn at random between equals. */
    private static RegisteredPlayer winnerOrLeader(final Match match) {
        if (match.isMatchOver()) {
            return match.getWinner();
        }
        final List<RegisteredPlayer> players = new ArrayList<>(match.getPlayers());
        Collections.shuffle(players, MyRandom.getRandom());
        return Collections.max(players, Comparator.comparingInt(p -> match.getGamesWonByTeam(p.getTeamNumber())));
    }

    private static void argumentHelp() {
        System.out.println("Syntax: forge.exe sim -d <deck1[.dck]> ... <deckX[.dck]> -D [D] -n [N] -m [M] -t [T] -p [P] -f [F] -s [S] -a [A] -mc [on|off] -q");
        System.out.println("\tsim - stands for simulation mode");
        System.out.println("\tdeck1 (or deck2,...,X) - constructed deck name or filename (has to be quoted when contains multiple words)");
        System.out.println("\tdeck is treated as file if it ends with a dot followed by three numbers or letters");
        System.out.println("\tD - absolute directory to load decks from");
        System.out.println("\tN - number of games, defaults to 1 (Ignores match setting)");
        System.out.println("\tM - Play full match of X games, typically 1,3,5 games. (Optional, overrides N)");
        System.out.println("\tT - Type of tournament to run with all provided decks (Bracket, RoundRobin, Swiss)");
        System.out.println("\tP - Amount of players per match (used only with Tournaments, defaults to 2)");
        System.out.println("\tF - format of games, defaults to constructed");
        System.out.println("\tS - RNG seed for simulation");
        System.out.println("	alt - alternate which player takes the first turn each game");
        System.out.println("	pgs - reseed each game from seed+index (for paired comparisons)");
        System.out.println("\tA - AI profile per player, in the same order as the decks (e.g. -a Default Experimental)");
        System.out.println("\tc - Clock flag. Set the maximum time in seconds before calling the match a draw, defaults to 120.");
        System.out.println("\tmc - Flat Monte Carlo AI refinement for this run, on, max or off (default off in simulations; max = desktop strength). Prints timing statistics at the end when on.");
        System.out.println("\tq - Quiet flag. Output just the game result, not the entire game log.");
        System.out.println("	simai - Use the look-ahead simulation AI for every player instead of the heuristic one. Much slower.");
        System.out.println("	simunsupported - Let the AI cast cards marked AI:RemoveDeck:All instead of never playing them.");
        System.out.println("	simvetofix - Correct the AI checks that veto a cast on inputs that do not exist yet (see AiController).");
        System.out.println("	simslotorder - Build each library in its .dck file's order, so a one-card swap moves nothing else.");
        System.out.println("	simplant <card> - After mulligans, move that card of the first deck to a seeded depth in its library.");
        System.out.println("	simplantdepth <n> - Plant within the top n cards (default 30).");
        System.out.println("	simplantmix <p> - Plant in the top in this share of games, anywhere in the rest (default 1).");
        System.out.println("	simlogtop <n> - Print the first deck's kept hand and the top n cards of its library.");
        System.out.println("	simtrack <card> - After each game, print the zone that card of the first deck ended in.");
        System.out.println("	simtwins <decks> - Print, for each game, which of these versions of the first deck would have played it too.");
        System.out.println("	simgames <numbers> - Play only these games of the batch, counted from 0.");
        System.out.println("	simserver - On its own: stay open and play one batch per line of standard input (tab-separated arguments).");
    }

    public static void simulateSingleMatch(final Match mc, int iGame, boolean outputGamelog) {
        final StopWatch sw = new StopWatch();
        sw.start();

        final long cutShort = AITimeoutTracker.expiredCount();
        boolean slow = false;
        boolean failed = false;
        final Game g1 = mc.createGame();
        g1.setNoGUIUser();
        if (flatMonteCarlo != null) {
            g1.AI_FLAT_MONTE_CARLO = flatMonteCarlo;
            g1.AI_FLAT_MONTE_CARLO_MAX = Boolean.TRUE.equals(flatMonteCarloMax);
        }
        // will run match in the same thread
        try {
            TimeLimitedCodeBlock.runWithTimeout(() -> {
                mc.startGame(g1);
                sw.stop();
            }, mc.getRules().getSimTimeout(), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            slow = true;
            System.out.println("Stopping slow match as draw");
        } catch (Exception | StackOverflowError e) {
            failed = true;
            e.printStackTrace();
        } finally {
            if (sw.isStarted()) {
                sw.stop();
            }
            g1.setGameOver(GameEndReason.Draw);
        }

        List<GameLogEntry> log;
        if (outputGamelog) {
            log = g1.getGameLog().getLogEntries(null);
        } else {
            log = g1.getGameLog().getLogEntries(GameLogEntryType.MATCH_RESULTS);
        }
        Collections.reverse(log);
        for (GameLogEntry l : log) {
            System.out.println(l);
        }

        if (trackedCard != null && !g1.getRegisteredPlayers().isEmpty()) {
            Player first = g1.getRegisteredPlayers().get(0);
            String where = "absent";
            for (ZoneType zone : new ZoneType[] {ZoneType.Library, ZoneType.Hand, ZoneType.Battlefield,
                    ZoneType.Graveyard, ZoneType.Exile, ZoneType.Command, ZoneType.Stack}) {
                CardCollectionView cards = first.getCardsIn(zone);
                for (int k = 0; k < cards.size(); k++) {
                    // Tokens (a Jace token from Empower, say) have no PaperCard: skip them, never dereference.
                    if (cards.get(k).getPaperCard() != null
                            && Match.slotName(trackedCard).equals(Match.slotName(cards.get(k).getPaperCard().getName()))) {
                        where = zone == ZoneType.Library ? "Library " + k + " of " + cards.size() : zone.name();
                        break;
                    }
                }
                if (!where.equals("absent")) {
                    break;
                }
            }
            System.out.println("Track: " + first.getName() + " " + trackedCard + " " + where);
        }

        if (g1.getLibraryWatch() != null) {
            // A game that the clock cut into, or one that failed, need not go the same way when it is played again.
            final boolean repeatable = !slow && !failed && AITimeoutTracker.expiredCount() == cutShort;
            StringBuilder same = new StringBuilder("Twins:");
            if (repeatable) {
                g1.getLibraryWatch().survivors().forEach(t -> same.append(' ').append(t));
            }
            System.out.println(same.length() > 6 ? same : same.append(repeatable ? " none" : " unknown"));
            if (Boolean.getBoolean("forge.twinTrace")) {
                String[] losses = g1.getLibraryWatch().losses();
                for (int t = 0; t < losses.length; t++) {
                    System.out.println("TwinLost: " + (t + 1) + " " + losses[t]);
                }
            }
        }

        // If both players life totals to 0 in a single turn, the game should end in a draw
        if (g1.getOutcome().isDraw()) {
            System.out.printf("\nGame Result: Game %d ended in a Draw! Took %d ms.%n", 1 + iGame, sw.getTime());
        } else {
            System.out.printf("\nGame Result: Game %d ended in %d ms. %s has won!\n%n", 1 + iGame, sw.getTime(), g1.getOutcome().getWinningLobbyPlayer().getName());
        }
    }

    private static void simulateTournament(Map<String, List<String>> params, GameRules rules, boolean outputGamelog) {
        String tournament = params.get("t").get(0);
        AbstractTournament tourney = null;
        int matchPlayers = params.containsKey("p") ? Integer.parseInt(params.get("p").get(0)) : 2;

        DeckGroup deckGroup = new DeckGroup("SimulatedTournament");
        List<TournamentPlayer> players = new ArrayList<>();
        int numPlayers = 0;
        if (params.containsKey("d")) {
            for (String deck : params.get("d")) {
                Deck d = deckFromCommandLineParameter(deck, rules.getGameType(), null);
                if (d == null) {
                    System.out.println(TextUtil.concatNoSpace("Could not load deck - ", deck, ", match cannot start"));
                    return;
                }

                deckGroup.addAiDeck(d);
                players.add(new TournamentPlayer(GamePlayerUtil.createAiPlayer(d.getName(), 0), numPlayers));
                numPlayers++;
            }
        }

        if (params.containsKey("D")) {
            // Load decks from the specified directory
            String foldName = params.get("D").get(0);
            File folder = new File(foldName);
            if (!folder.isDirectory()) {
                System.out.println("Directory not found - " + foldName);
            } else {
                for (File deck : folder.listFiles((dir, name) -> name.endsWith(".dck"))) {
                    Deck d = DeckSerializer.fromFile(deck);
                    if (d == null) {
                        System.out.println(TextUtil.concatNoSpace("Could not load deck - ", deck.getName(), ", match cannot start"));
                        return;
                    }
                    deckGroup.addAiDeck(d);
                    players.add(new TournamentPlayer(GamePlayerUtil.createAiPlayer(d.getName(), 0), numPlayers));
                    numPlayers++;
                }
            }
        }

        if (numPlayers == 0) {
            System.out.println("No decks/Players found. Please try again.");
        }

        if ("bracket".equalsIgnoreCase(tournament)) {
            tourney = new TournamentBracket(players, matchPlayers);
        } else if ("roundrobin".equalsIgnoreCase(tournament)) {
            tourney = new TournamentRoundRobin(players, matchPlayers);
        } else if ("swiss".equalsIgnoreCase(tournament)) {
            tourney = new TournamentSwiss(players, matchPlayers);
        }
        if (tourney == null) {
            System.out.println("Failed to initialize tournament, bailing out");
            return;
        }

        tourney.initializeTournament();

        String lastWinner = "";
        int curRound = 0;
        System.out.println(TextUtil.concatNoSpace("Starting a ", tournament, " tournament with ",
                String.valueOf(numPlayers), " players over ",
                String.valueOf(tourney.getTotalRounds()), " rounds"));
        while (!tourney.isTournamentOver()) {
            if (tourney.getActiveRound() != curRound) {
                if (curRound != 0) {
                    System.out.println(TextUtil.concatNoSpace("End Round - ", String.valueOf(curRound)));
                }
                curRound = tourney.getActiveRound();
                System.out.println();
                System.out.println(TextUtil.concatNoSpace("Round ", String.valueOf(curRound), " Pairings:"));

                for (TournamentPairing pairing : tourney.getActivePairings()) {
                    System.out.println(pairing.outputHeader());
                }
                System.out.println();
            }

            TournamentPairing pairing = tourney.getNextPairing();
            List<RegisteredPlayer> regPlayers = AbstractTournament.registerTournamentPlayers(pairing, deckGroup);

            StringBuilder sb = new StringBuilder();
            sb.append("Round ").append(tourney.getActiveRound()).append(" - ");
            sb.append(pairing.outputHeader());
            System.out.println(sb.toString());

            if (!pairing.isBye()) {
                Match mc = new Match(rules, regPlayers, "TourneyMatch");

                int exceptions = 0;
                int iGame = 0;
                while (!mc.isMatchOver() && iGame < maxGames(mc)) {
                    // play games until the match ends
                    try {
                        simulateSingleMatch(mc, iGame, outputGamelog);
                        iGame++;
                    } catch (Exception e) {
                        exceptions++;
                        System.out.println(e.toString());
                        if (exceptions > 5) {
                            System.out.println("Exceeded number of exceptions thrown. Abandoning match...");
                            break;
                        } else {
                            System.out.println("Game threw exception. Abandoning game and continuing...");
                        }
                    }

                }
                LobbyPlayer winner = winnerOrLeader(mc).getPlayer();
                for (TournamentPlayer tp : pairing.getPairedPlayers()) {
                    if (winner.equals(tp.getPlayer())) {
                        pairing.setWinner(tp);
                        lastWinner = winner.getName();
                        System.out.println(TextUtil.concatNoSpace("Match Winner - ", lastWinner, "!"));
                        System.out.println();
                        break;
                    }
                }
            }

            tourney.reportMatchCompletion(pairing);
        }
        tourney.outputTournamentResults();
    }

    public static Match simulateOffthreadGame(List<Deck> decks, GameType format, int games) {
        return null;
    }

    /**
     * The generator that places game iGame's planted card: its own, seeded by the game's seed,
     * so both versions of a paired comparison plant at the same depth and the game's random
     * stream is not touched. The constants decorrelate it from the game's Random(seed + iGame).
     */
    static Random plantRandom(Long seed, int iGame) {
        long base = seed == null ? 0L : seed;
        return new Random((base + iGame) * 0x9E3779B97F4A7C15L + 0x2545F4914F6CDD1DL);
    }

    /**
     * One card name per copy, in the order the [Main] section of a .dck file lists them.
     * A line is "N Name" with optional "|SET|art" after the name and "+" for a foil.
     */
    static List<String> readMainOrder(File deckFile) {
        List<String> order = new ArrayList<>();
        boolean inMain = false;
        try {
            for (String raw : java.nio.file.Files.readAllLines(deckFile.toPath(), java.nio.charset.StandardCharsets.UTF_8)) {
                String line = raw.trim();
                if (line.startsWith("[")) {
                    inMain = line.equalsIgnoreCase("[Main]");
                    continue;
                }
                if (!inMain || line.isEmpty()) {
                    continue;
                }
                int space = line.indexOf(' ');
                int count = 1;
                String name = line;
                if (space > 0 && line.substring(0, space).chars().allMatch(Character::isDigit)) {
                    count = Integer.parseInt(line.substring(0, space));
                    name = line.substring(space + 1);
                }
                int bar = name.indexOf('|');
                if (bar >= 0) {
                    name = name.substring(0, bar);
                }
                name = name.trim();
                if (name.endsWith("+")) {
                    name = name.substring(0, name.length() - 1).trim();
                }
                for (int k = 0; k < count; k++) {
                    order.add(name);
                }
            }
        } catch (java.io.IOException e) {
            System.out.println("Could not read deck order from " + deckFile + ": " + e.getMessage());
            return null;
        }
        return order;
    }

    private static File deckFileFromCommandLineParameter(String deckname, GameType type, String deckDir) {
        int dotpos = deckname.lastIndexOf('.');
        if (dotpos > 0 && dotpos == deckname.length() - 4) {
            String baseDir = deckDir != null ? deckDir : (type.getDeckFormat().hasCommander() ?
                    ForgeConstants.DECK_COMMANDER_DIR : ForgeConstants.DECK_CONSTRUCTED_DIR);
            if (!baseDir.endsWith(File.separator)) {
                baseDir += File.separator;
            }
            File f = new File(baseDir + deckname);
            return f.exists() ? f : null;
        }
        return null;
    }

    private static Deck deckFromCommandLineParameter(String deckname, GameType type, String deckDir) {
        int dotpos = deckname.lastIndexOf('.');
        if (dotpos > 0 && dotpos == deckname.length() - 4) {
            String baseDir = deckDir != null ? deckDir : (type.getDeckFormat().hasCommander() ?
                    ForgeConstants.DECK_COMMANDER_DIR : ForgeConstants.DECK_CONSTRUCTED_DIR);

            if (!baseDir.endsWith(File.separator)) {
                baseDir += File.separator;
            }

            File f = new File(baseDir + deckname);
            if (!f.exists()) {
                System.out.println("No deck found in " + baseDir);
            }

            return DeckSerializer.fromFile(f);
        }

        IStorage<Deck> deckStore = null;

        // Add other game types here...
        if (type.getDeckFormat().hasCommander()) {
            deckStore = FModel.getDecks().getCommander();
        } else {
            deckStore = FModel.getDecks().getConstructed();
        }

        return deckStore.get(deckname);
    }

}

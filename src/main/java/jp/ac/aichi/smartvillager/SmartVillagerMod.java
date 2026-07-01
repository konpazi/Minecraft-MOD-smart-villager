package jp.ac.aichi.smartvillager;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Smart Villager Mod のエントリーポイントです。
 *
 * <p>MVPではMixinを使わず、サーバーtickイベントから読み込み済みの村人を
 * 1秒ごとに確認します。シングルプレイでも内部サーバー上で動作するため、
 * 判定とチャット送信をサーバー側にまとめています。</p>
 */
public final class SmartVillagerMod implements ModInitializer {
	public static final String MOD_ID = "smart_villager";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	private static final int CHECK_INTERVAL_TICKS = 20;
	private static final long COOLDOWN_TICKS = 20L * 30L;
	private static final double PLAYER_RANGE = 5.0;
	private static final double ZOMBIE_RANGE = 10.0;

	private enum Personality {
		NORMAL,
		COWARD,
		MERCHANT,
		CALM
	}

	private enum ReactionType {
		GREETING,
		EMERALD,
		NIGHT,
		ZOMBIE
	}

	private static final Map<Personality, List<String>> GREETING_MESSAGES = Map.of(
			Personality.NORMAL, List.of("こんにちは！", "今日はいい天気ですね", "何か用ですか？"),
			Personality.COWARD, List.of("こ、こんにちは……", "びっくりしました。こんにちは。", "何かありましたか……？"),
			Personality.MERCHANT, List.of("いらっしゃいませ！", "何かお探しですか？", "いい取引日和ですね！"),
			Personality.CALM, List.of("こんにちは。", "今日ものんびりしていますね。", "少し休んでいきますか？")
	);

	private static final Map<Personality, List<String>> EMERALD_MESSAGES = Map.of(
			Personality.NORMAL, List.of("エメラルドを持っていますね！", "取引しますか？", "それは村では貴重なものです"),
			Personality.COWARD, List.of("そ、それはエメラルドですね……", "落とさないように気をつけてください……", "そんな貴重なもの、少し緊張します……"),
			Personality.MERCHANT, List.of("いいエメラルドですね。取引しませんか？", "そのエメラルド、価値がありますよ！", "商談の準備はできています！"),
			Personality.CALM, List.of("立派なエメラルドですね。", "きれいな緑色ですね。", "大切に持っていてくださいね。")
	);

	private static final Map<Personality, List<String>> NIGHT_MESSAGES = Map.of(
			Personality.NORMAL, List.of("もう夜ですね", "そろそろ家に戻らないと", "夜は危険です"),
			Personality.COWARD, List.of("夜です……早く隠れましょう！", "暗いのは苦手です……", "こ、怖い音が聞こえませんか？"),
			Personality.MERCHANT, List.of("夜間営業は危険ですね。", "店じまいの時間です。", "安全第一で、取引はまた明日にしましょう。"),
			Personality.CALM, List.of("静かな夜ですね。", "暗くなってきました。気をつけてください。", "無理せず休みましょう。")
	);

	private static final Map<Personality, List<String>> ZOMBIE_MESSAGES = Map.of(
			Personality.NORMAL, List.of("ゾンビが近くにいます！", "危険です！逃げてください！", "村が襲われています！"),
			Personality.COWARD, List.of("ひっ……ゾンビです！逃げましょう！", "こ、こっちに来ています！", "誰か助けてください！"),
			Personality.MERCHANT, List.of("店どころではありません、危険です！", "商品より命が大事です！", "今は取引中止です、避難しましょう！"),
			Personality.CALM, List.of("落ち着いてください。ゾンビが近くにいます。", "慌てず距離を取りましょう。", "危険ですが、冷静に動きましょう。")
	);

	/**
	 * UUIDごとに、その村人が最後に発言したサーバーtickを保存します。
	 * ワールドを開き直したときに古い状態が残らないよう、サーバー停止時に破棄します。
	 */
	private final Map<UUID, Long> lastSpeechTicks = new HashMap<>();
	private int ticksUntilCheck = CHECK_INTERVAL_TICKS;

	@Override
	public void onInitialize() {
		ServerTickEvents.END_SERVER_TICK.register(this::onEndServerTick);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			lastSpeechTicks.clear();
			ticksUntilCheck = CHECK_INTERVAL_TICKS;
		});

		LOGGER.info("Smart Villager Mod initialized.");
	}

	private void onEndServerTick(MinecraftServer server) {
		ticksUntilCheck--;
		if (ticksUntilCheck > 0) {
			return;
		}
		ticksUntilCheck = CHECK_INTERVAL_TICKS;

		long currentTick = server.getTickCount();
		for (ServerLevel level : server.getAllLevels()) {
			checkLevel(level, currentTick);
		}
	}

	private void checkLevel(ServerLevel level, long currentTick) {
		/*
		 * 全チャンクの全村人を走査せず、各プレイヤーの5ブロック以内にいる
		 * 読み込み済み村人だけを候補にします。同じ村人を重複処理しないようUUIDで管理します。
		 */
		Set<UUID> checkedVillagers = new java.util.HashSet<>();

		for (ServerPlayer player : level.players()) {
			AABB searchBox = player.getBoundingBox().inflate(PLAYER_RANGE);
			List<Villager> nearbyVillagers = level.getEntitiesOfClass(
					Villager.class,
					searchBox,
					villager -> villager.isAlive()
							&& villager.distanceToSqr(player) <= PLAYER_RANGE * PLAYER_RANGE
			);

			for (Villager villager : nearbyVillagers) {
				if (checkedVillagers.add(villager.getUUID())) {
					checkVillager(level, villager, currentTick);
				}
			}
		}
	}

	private void checkVillager(ServerLevel level, Villager villager, long currentTick) {
		Long lastSpeechTick = lastSpeechTicks.get(villager.getUUID());
		if (lastSpeechTick != null && currentTick - lastSpeechTick < COOLDOWN_TICKS) {
			return;
		}

		List<ServerPlayer> nearbyPlayers = level.getEntitiesOfClass(
				ServerPlayer.class,
				villager.getBoundingBox().inflate(PLAYER_RANGE),
				player -> player.isAlive()
						&& player.distanceToSqr(villager) <= PLAYER_RANGE * PLAYER_RANGE
		);
		if (nearbyPlayers.isEmpty()) {
			return;
		}

		// 優先順位: ゾンビ > エメラルド > 夜 > 通常挨拶
		ReactionType reactionType;
		if (hasNearbyZombie(level, villager)) {
			reactionType = ReactionType.ZOMBIE;
		} else if (nearbyPlayers.stream().anyMatch(SmartVillagerMod::isHoldingEmerald)) {
			reactionType = ReactionType.EMERALD;
		} else if (isNight(level)) {
			reactionType = ReactionType.NIGHT;
		} else {
			reactionType = ReactionType.GREETING;
		}

		Personality personality = getPersonality(villager.getUUID());
		List<String> messages = getMessages(reactionType, personality);
		String selectedMessage = messages.get(ThreadLocalRandom.current().nextInt(messages.size()));
		Component chatMessage = Component.literal("[村人] " + selectedMessage);

		// 発言はこの村人から5ブロック以内にいるプレイヤーだけに送ります。
		for (ServerPlayer nearbyPlayer : nearbyPlayers) {
			nearbyPlayer.sendSystemMessage(chatMessage);
		}
		lastSpeechTicks.put(villager.getUUID(), currentTick);
	}

	private boolean hasNearbyZombie(ServerLevel level, Villager villager) {
		return !level.getEntitiesOfClass(
				Zombie.class,
				villager.getBoundingBox().inflate(ZOMBIE_RANGE),
				zombie -> zombie.isAlive()
						&& zombie.distanceToSqr(villager) <= ZOMBIE_RANGE * ZOMBIE_RANGE
		).isEmpty();
	}

	private static boolean isNight(ServerLevel level) {
		/*
		 * Minecraft 26.2では従来のLevel#isDayではなくclock APIが使われます。
		 * オーバーワールド時刻を1日（24000 tick）に丸め、日没後から夜明け前を夜とします。
		 */
		long timeOfDay = Math.floorMod(level.getOverworldClockTime(), 24_000L);
		return timeOfDay >= 13_000L && timeOfDay < 23_000L;
	}

	private static boolean isHoldingEmerald(ServerPlayer player) {
		return player.getMainHandItem().is(Items.EMERALD)
				|| player.getOffhandItem().is(Items.EMERALD);
	}

	private static Personality getPersonality(UUID uuid) {
		Personality[] personalities = Personality.values();
		int index = Math.floorMod(uuid.hashCode(), personalities.length);
		return personalities[index];
	}

	private static List<String> getMessages(ReactionType reactionType, Personality personality) {
		return switch (reactionType) {
			case GREETING -> GREETING_MESSAGES.get(personality);
			case EMERALD -> EMERALD_MESSAGES.get(personality);
			case NIGHT -> NIGHT_MESSAGES.get(personality);
			case ZOMBIE -> ZOMBIE_MESSAGES.get(personality);
		};
	}
}

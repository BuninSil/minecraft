package dev.buninsil.nexusbuddy.client;

import com.google.gson.JsonObject;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Client-side bounded navigator. All Minecraft state access must happen from the client thread.
 */
public final class Navigator {
    private static final int DEFAULT_RADIUS = 20;
    private static final int MAX_NODES = 2500;
    private static final int RECALC_TICKS = 100;
    private static final int STUCK_TICKS = 45;
    private static final double STUCK_EPSILON = 0.08D;
    private static final int MAX_TOTAL_TICKS = 20 * 60 * 3; // 3 minutes
    private static final int MAX_RETRIES = 8;
    private static final double ARRIVAL_DIST_SQ = 2.25D; // within ~1.5 blocks

    private enum Mode { NONE, NAVIGATE, FOLLOW }

    private static Mode mode = Mode.NONE;
    private static BlockPos targetBlock;
    private static String followName;
    private static List<BlockPos> path = new ArrayList<>();
    private static int pathIndex;
    private static int ticksActive;
    private static int ticksSinceRecalc;
    private static int stuckTicks;
    private static Vec3 lastPos;
    private static int retries;
    private static String reason = "idle";
    private static boolean active;
    private static int lastPathLength;

    private Navigator() {}

    public static synchronized boolean navigateTo(BlockPos target) {
        if (target == null) {
            stopInternal("invalid target");
            return false;
        }
        mode = Mode.NAVIGATE;
        targetBlock = target.immutable();
        followName = null;
        active = true;
        reason = "navigating";
        ticksActive = 0;
        ticksSinceRecalc = RECALC_TICKS; // force immediate plan
        stuckTicks = 0;
        lastPos = null;
        retries = 0;
        path.clear();
        pathIndex = 0;
        lastPathLength = 0;
        return true;
    }

    public static synchronized boolean follow(String playerName) {
        if (playerName == null || playerName.isBlank()) {
            stopInternal("invalid player name");
            return false;
        }
        mode = Mode.FOLLOW;
        followName = playerName.trim();
        targetBlock = null;
        active = true;
        reason = "following";
        ticksActive = 0;
        ticksSinceRecalc = RECALC_TICKS;
        stuckTicks = 0;
        lastPos = null;
        retries = 0;
        path.clear();
        pathIndex = 0;
        lastPathLength = 0;
        return true;
    }

    public static synchronized void stay() {
        mode = Mode.NONE;
        active = false;
        targetBlock = null;
        followName = null;
        path.clear();
        pathIndex = 0;
        retries = 0;
        stuckTicks = 0;
        ticksActive = 0;
        ticksSinceRecalc = 0;
        reason = "staying";
        // Actual key release is performed on client tick / stop() for safety.
    }

    public static synchronized void stop() {
        stopInternal("stopped");
    }

    public static synchronized boolean isActive() {
        return active;
    }

    public static synchronized void onWorldExit() {
        stopInternal("world exit");
    }

    public static synchronized JsonObject status() {
        JsonObject out = new JsonObject();
        out.addProperty("active", active);
        out.addProperty("mode", mode.name().toLowerCase(Locale.ROOT));
        out.addProperty("reason", reason);
        out.addProperty("stuck", stuckTicks >= STUCK_TICKS);
        out.addProperty("stuckTicks", stuckTicks);
        out.addProperty("pathLength", Math.max(0, lastPathLength - pathIndex));
        out.addProperty("retries", retries);
        out.addProperty("ticksActive", ticksActive);
        if (targetBlock != null) {
            JsonObject t = new JsonObject();
            t.addProperty("x", targetBlock.getX());
            t.addProperty("y", targetBlock.getY());
            t.addProperty("z", targetBlock.getZ());
            out.add("target", t);
        }
        if (followName != null) {
            out.addProperty("follow", followName);
        }
        return out;
    }

    public static void onClientTick(Minecraft mc) {
        if (mc == null) {
            return;
        }
        LocalPlayer player = mc.player;
        Level level = mc.level;
        boolean shouldRelease;
        Mode localMode;
        synchronized (Navigator.class) {
            shouldRelease = !active;
            localMode = mode;
        }
        if (player == null || level == null) {
            synchronized (Navigator.class) {
                if (active || localMode != Mode.NONE) {
                    stopInternal("not in world");
                }
            }
            releaseMovementKeys(mc);
            return;
        }

        Snapshot snap;
        synchronized (Navigator.class) {
            if (!active) {
                // keep keys released if we were asked to stay/stop
                if ("staying".equals(reason) || "stopped".equals(reason) || "world exit".equals(reason) || "idle".equals(reason)) {
                    releaseMovementKeys(mc);
                }
                return;
            }
            ticksActive++;
            ticksSinceRecalc++;
            if (ticksActive > MAX_TOTAL_TICKS) {
                stopInternal("timeout");
                releaseMovementKeys(mc);
                return;
            }
            if (retries > MAX_RETRIES) {
                stopInternal("retry limit exceeded");
                releaseMovementKeys(mc);
                return;
            }

            Vec3 pos = player.position();
            if (lastPos != null && pos.distanceToSqr(lastPos) < STUCK_EPSILON * STUCK_EPSILON) {
                stuckTicks++;
            } else {
                stuckTicks = 0;
                lastPos = pos;
            }

            BlockPos resolvedTarget = resolveTarget(level, player);
            if (resolvedTarget == null) {
                if (mode == Mode.FOLLOW) {
                    reason = "follow target not found";
                    // keep trying for a while but don't spin pathfinding
                    releaseMovementKeys(mc);
                    if (ticksActive > 20 * 30) {
                        stopInternal("follow target missing too long");
                    }
                    return;
                }
                stopInternal("no target");
                releaseMovementKeys(mc);
                return;
            }

            boolean targetChanged = targetBlock == null || !targetBlock.equals(resolvedTarget);
            targetBlock = resolvedTarget;
            if (targetChanged) {
                ticksSinceRecalc = RECALC_TICKS;
                path.clear();
                pathIndex = 0;
            }

            if (isNearGoal(player, targetBlock, mode)) {
                stopInternal("arrived");
                releaseMovementKeys(mc);
                return;
            }

            boolean noPath = path.isEmpty() || pathIndex >= path.size();
            boolean needRecalc = (noPath && ticksSinceRecalc >= 20) || ticksSinceRecalc >= RECALC_TICKS || stuckTicks >= STUCK_TICKS;
            if (needRecalc) {
                if (stuckTicks >= STUCK_TICKS) {
                    retries++;
                    reason = "stuck, recalculating";
                    stuckTicks = 0;
                }
                List<BlockPos> newPath = computePath(level, player.blockPosition(), targetBlock, DEFAULT_RADIUS, MAX_NODES, mode);
                ticksSinceRecalc = 0;
                if (newPath.isEmpty()) {
                    path.clear();
                    pathIndex = 0;
                    lastPathLength = 0;
                    reason = "no path";
                    retries++;
                    releaseMovementKeys(mc);
                    if (retries > MAX_RETRIES) {
                        stopInternal("no path (retry limit)");
                    }
                    return;
                }
                path = newPath;
                pathIndex = 0;
                lastPathLength = path.size();
                reason = mode == Mode.FOLLOW ? "following" : "navigating";
            }

            // advance along path
            while (pathIndex < path.size() && isAtNode(player, path.get(pathIndex))) {
                pathIndex++;
            }
            if (pathIndex >= path.size()) {
                if (isNearGoal(player, targetBlock, mode)) {
                    stopInternal("arrived");
                    releaseMovementKeys(mc);
                    return;
                }
                // force replan next tick
                ticksSinceRecalc = RECALC_TICKS;
                releaseMovementKeys(mc);
                return;
            }
            snap = new Snapshot(path.get(pathIndex), targetBlock, mode);
        }

        applyMovement(mc, player, snap.nextNode);
    }

    private static void applyMovement(Minecraft mc, LocalPlayer player, BlockPos nextNode) {
        Vec3 target = Vec3.atCenterOf(nextNode);
        double dx = target.x - player.getX();
        double dz = target.z - player.getZ();
        double flatDistSq = dx * dx + dz * dz;
        float desiredYaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)));
        float yawDelta = wrapDegrees(desiredYaw - player.getYRot());
        // Smooth-ish turn to avoid jerky snapping; still deterministic and client-side.
        float newYaw = player.getYRot() + clamp(yawDelta, -25.0f, 25.0f);
        player.setYRot(newYaw);
        player.setYHeadRot(newYaw);

        boolean forward = flatDistSq > 0.04D && Math.abs(yawDelta) < 80.0f;
        boolean left = yawDelta < -20.0f;
        boolean right = yawDelta > 20.0f;

        // Jump if next node is above or there is a block in front.
        boolean needJump = nextNode.getY() > player.blockPosition().getY()
                || (forward && isBlockedAhead(player));

        mc.options.keyUp.setDown(forward);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(left && !right);
        mc.options.keyRight.setDown(right && !left);
        mc.options.keyJump.setDown(needJump);
        mc.options.keySprint.setDown(forward && Math.abs(yawDelta) < 10.0f && !needJump);
        mc.options.keyShift.setDown(false);
    }

    private static boolean isBlockedAhead(LocalPlayer player) {
        Vec3 look = player.getLookAngle();
        Vec3 ahead = player.position().add(look.x * 0.8D, 0.0D, look.z * 0.8D);
        BlockPos feet = BlockPos.containing(ahead.x, player.getY(), ahead.z);
        Level level = player.level();
        BlockState state = level.getBlockState(feet);
        return !state.getCollisionShape(level, feet).isEmpty() && !isPassableDoorLike(state);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float wrapDegrees(float value) {
        float v = value % 360.0f;
        if (v >= 180.0f) v -= 360.0f;
        if (v < -180.0f) v += 360.0f;
        return v;
    }

    private static boolean isAtNode(LocalPlayer player, BlockPos node) {
        double dx = player.getX() - (node.getX() + 0.5D);
        double dz = player.getZ() - (node.getZ() + 0.5D);
        double dy = Math.abs(player.getY() - node.getY());
        return dx * dx + dz * dz <= 0.7D * 0.7D && dy <= 1.25D;
    }

    private static boolean isNearGoal(LocalPlayer player, BlockPos target, Mode mode) {
        if (target == null) return false;
        Vec3 goalCenter = Vec3.atCenterOf(target);
        double distSq = player.position().distanceToSqr(goalCenter);
        if (mode == Mode.FOLLOW) {
            return distSq <= 3.5D * 3.5D;
        }
        // navigate: close enough to any approach around block or to the block itself
        if (distSq <= ARRIVAL_DIST_SQ + 4.0D) {
            // if within 2.5 blocks of target center, good enough for "approach"
            if (distSq <= 2.5D * 2.5D) return true;
        }
        BlockPos p = player.blockPosition();
        if (Math.abs(p.getX() - target.getX()) <= 2 && Math.abs(p.getZ() - target.getZ()) <= 2 && Math.abs(p.getY() - target.getY()) <= 2) {
            return distSq <= 3.0D * 3.0D;
        }
        return false;
    }

    private static BlockPos resolveTarget(Level level, LocalPlayer player) {
        if (mode == Mode.NAVIGATE) {
            return targetBlock;
        }
        if (mode == Mode.FOLLOW) {
            if (followName == null) return null;
            Player found = null;
            for (Player other : level.players()) {
                if (other == player) continue;
                String name = other.getGameProfile().getName();
                if (name != null && name.equalsIgnoreCase(followName)) {
                    found = other;
                    break;
                }
            }
            if (found == null) return null;
            BlockPos pos = found.blockPosition();
            // choose a safe standable position near the followed player
            BlockPos best = findApproachNode(level, player.blockPosition(), pos, DEFAULT_RADIUS);
            return best != null ? best : pos;
        }
        return null;
    }

    private static void stopInternal(String newReason) {
        active = false;
        mode = Mode.NONE;
        targetBlock = null;
        followName = null;
        path.clear();
        pathIndex = 0;
        lastPathLength = 0;
        ticksActive = 0;
        ticksSinceRecalc = 0;
        stuckTicks = 0;
        lastPos = null;
        retries = 0;
        reason = newReason == null ? "stopped" : newReason;
    }

    private static void releaseMovementKeys(Minecraft mc) {
        if (mc == null || mc.options == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyShift.setDown(false);
    }

    private record Snapshot(BlockPos nextNode, BlockPos target, Mode mode) {}

    private static List<BlockPos> computePath(Level level, BlockPos start, BlockPos goalTarget, int radius, int maxNodes, Mode mode) {
        BlockPos startNode = findStandableNear(level, start, 2);
        if (startNode == null) startNode = start.immutable();
        if (!isStandable(level, startNode)) {
            // allow starting from current pos even if not perfect; try to find nearest standable
            BlockPos adjusted = findStandableNear(level, startNode, 3);
            if (adjusted != null) startNode = adjusted;
        }

        Set<BlockPos> goals = buildGoalNodes(level, startNode, goalTarget, mode);
        if (goals.isEmpty()) {
            // fall back to standable near target
            BlockPos near = findStandableNear(level, goalTarget, 2);
            if (near != null) goals.add(near);
        }
        if (goals.isEmpty()) return List.of();
        if (goals.contains(startNode)) return List.of(startNode);

        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingInt(n -> n.f));
        Map<Long, Integer> bestG = new HashMap<>();
        Set<Long> closed = new HashSet<>();

        Node startN = new Node(startNode, null, 0, heuristic(startNode, goals), 0);
        open.add(startN);
        bestG.put(startNode.asLong(), 0);

        Node bestSoFar = startN;
        int explored = 0;
        while (!open.isEmpty() && explored < maxNodes) {
            Node current = open.poll();
            explored++;
            long curKey = current.pos.asLong();
            Integer known = bestG.get(curKey);
            if (known != null && current.g > known) {
                continue;
            }
            if (heuristic(current.pos, goals) < heuristic(bestSoFar.pos, goals)) {
                bestSoFar = current;
            }
            if (goals.contains(current.pos)) {
                return reconstruct(current);
            }
            closed.add(curKey);

            for (Step step : neighbors(current.pos)) {
                BlockPos next = step.pos;
                if (!withinBounds(startNode, goalTarget, next, radius + 4)) continue;
                long key = next.asLong();
                if (closed.contains(key)) continue;
                if (!canMove(level, current.pos, next, step.stepUp)) continue;
                int tentativeG = current.g + step.cost;
                Integer prev = bestG.get(key);
                if (prev != null && tentativeG >= prev) continue;
                bestG.put(key, tentativeG);
                int fallPenalty = Math.max(0, current.pos.getY() - next.getY()) * 2;
                int h = heuristic(next, goals);
                Node nn = new Node(next, current, tentativeG, tentativeG + h + fallPenalty, current.depth + 1);
                open.add(nn);
            }
        }

        // If no exact goal reached, return partial path to closest explored node if useful.
        if (bestSoFar != null && bestSoFar.parent != null && heuristic(bestSoFar.pos, goals) <= 3) {
            return reconstruct(bestSoFar);
        }
        return List.of();
    }

    private static boolean withinBounds(BlockPos start, BlockPos goal, BlockPos pos, int radius) {
        int minX = Math.min(start.getX(), goal.getX()) - radius;
        int maxX = Math.max(start.getX(), goal.getX()) + radius;
        int minZ = Math.min(start.getZ(), goal.getZ()) - radius;
        int maxZ = Math.max(start.getZ(), goal.getZ()) + radius;
        int minY = Math.min(start.getY(), goal.getY()) - 6;
        int maxY = Math.max(start.getY(), goal.getY()) + 6;
        return pos.getX() >= minX && pos.getX() <= maxX
                && pos.getZ() >= minZ && pos.getZ() <= maxZ
                && pos.getY() >= minY && pos.getY() <= maxY;
    }

    private static Set<BlockPos> buildGoalNodes(Level level, BlockPos start, BlockPos goalTarget, Mode mode) {
        Set<BlockPos> goals = new HashSet<>();
        if (mode == Mode.FOLLOW) {
            BlockPos near = findApproachNode(level, start, goalTarget, 4);
            if (near != null) goals.add(near);
            // also allow a small ring around player
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (Math.abs(dx) + Math.abs(dz) == 0) continue;
                    for (int dy = -2; dy <= 2; dy++) {
                        BlockPos p = goalTarget.offset(dx, dy, dz);
                        if (isStandable(level, p) && manhattan2d(p, goalTarget) <= 3) goals.add(p.immutable());
                    }
                }
            }
            return goals;
        }

        // Navigate: approach positions around target block on same/up/down Y.
        int[] dys = new int[] {0, 1, -1, 2, -2, 3, -3};
        int[][] offsets = new int[][] {{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1},{2,0},{-2,0},{0,2},{0,-2}};
        for (int dy : dys) {
            for (int[] o : offsets) {
                BlockPos p = goalTarget.offset(o[0], dy, o[1]);
                if (isStandable(level, p)) {
                    goals.add(p.immutable());
                }
            }
        }
        // also target top if it's standable
        BlockPos above = goalTarget.above();
        if (isStandable(level, above)) goals.add(above.immutable());
        if (isStandable(level, goalTarget)) goals.add(goalTarget.immutable());
        return goals;
    }

    private static BlockPos findApproachNode(Level level, BlockPos start, BlockPos goalTarget, int radius) {
        BlockPos best = null;
        int bestScore = Integer.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos p = goalTarget.offset(dx, dy, dz);
                    if (!isStandable(level, p)) continue;
                    int dGoal = manhattan2d(p, goalTarget);
                    if (dGoal < 1 || dGoal > radius) continue;
                    int score = dGoal * 10 + Math.abs(p.getY() - goalTarget.getY()) * 3 + manhattan2d(p, start);
                    if (score < bestScore) {
                        bestScore = score;
                        best = p.immutable();
                    }
                }
            }
        }
        return best;
    }

    private static BlockPos findStandableNear(Level level, BlockPos pos, int radius) {
        if (isStandable(level, pos)) return pos.immutable();
        BlockPos best = null;
        int bestDist = Integer.MAX_VALUE;
        for (int r = 1; r <= radius; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    for (int dy = -r; dy <= r; dy++) {
                        BlockPos p = pos.offset(dx, dy, dz);
                        if (!isStandable(level, p)) continue;
                        int d = Math.abs(dx) + Math.abs(dy) + Math.abs(dz);
                        if (d < bestDist) {
                            bestDist = d;
                            best = p.immutable();
                        }
                    }
                }
            }
            if (best != null) return best;
        }
        return null;
    }

    private static List<Step> neighbors(BlockPos pos) {
        List<Step> out = new ArrayList<>(16);
        int[][] dirs = new int[][] {{1,0},{-1,0},{0,1},{0,-1}};
        for (int[] d : dirs) {
            int nx = pos.getX() + d[0];
            int nz = pos.getZ() + d[1];
            // same level
            out.add(new Step(new BlockPos(nx, pos.getY(), nz), 10, false));
            // step up 1
            out.add(new Step(new BlockPos(nx, pos.getY() + 1, nz), 14, true));
            // step down 1..3
            out.add(new Step(new BlockPos(nx, pos.getY() - 1, nz), 12, false));
            out.add(new Step(new BlockPos(nx, pos.getY() - 2, nz), 16, false));
            out.add(new Step(new BlockPos(nx, pos.getY() - 3, nz), 20, false));
        }
        return out;
    }

    private static boolean canMove(Level level, BlockPos from, BlockPos to, boolean stepUp) {
        if (Objects.equals(from, to)) return false;
        if (!isStandable(level, to)) return false;
        int dy = to.getY() - from.getY();
        if (dy > 1) return false;
        if (dy < -3) return false;

        // For step up, ensure head clearance above current position.
        if (stepUp || dy == 1) {
            BlockPos aboveFromHead = from.above(2);
            if (!isPassableCell(level, aboveFromHead)) return false;
            // also destination feet/head already checked by isStandable
            return isPassableCell(level, from.above()) && isPassableCell(level, to) && isPassableCell(level, to.above());
        }

        // For drops, allow only if fall is <=3 and landing is safe (isStandable handles).
        if (dy < 0) {
            // ensure vertical shaft is passable.
            for (int y = from.getY(); y >= to.getY() + 2; y--) {
                // check intermediate space the body would pass through above destination
                BlockPos p = new BlockPos(to.getX(), y, to.getZ());
                if (!isPassableCell(level, p)) return false;
            }
            return true;
        }

        // flat move: just need current and target cells passable.
        return isPassableCell(level, from.above()) && isPassableCell(level, to) && isPassableCell(level, to.above());
    }

    private static boolean isStandable(Level level, BlockPos feetPos) {
        if (level == null || feetPos == null) return false;
        if (feetPos.getY() <= level.getMinBuildHeight() + 1) return false;
        if (feetPos.getY() >= level.getMaxBuildHeight() - 2) return false;
        if (!level.isInWorldBounds(feetPos) || !level.isInWorldBounds(feetPos.above())) return false;

        if (!isPassableCell(level, feetPos)) return false;
        if (!isPassableCell(level, feetPos.above())) return false;

        BlockPos belowPos = feetPos.below();
        BlockState below = level.getBlockState(belowPos);
        if (!isSafeSupport(level, belowPos, below)) return false;
        if (isDangerous(level, belowPos, below)) return false;

        // Avoid standing in dangerous blocks/fluids.
        BlockState feet = level.getBlockState(feetPos);
        BlockState head = level.getBlockState(feetPos.above());
        if (isDangerous(level, feetPos, feet) || isDangerous(level, feetPos.above(), head)) return false;
        if (!feet.getFluidState().isEmpty() || !head.getFluidState().isEmpty()) return false;

        return true;
    }

    private static boolean isPassableCell(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (isDangerous(level, pos, state)) return false;
        if (!state.getFluidState().isEmpty()) return false;
        return state.getCollisionShape(level, pos).isEmpty() || state.canBeReplaced() || isPassableDoorLike(state);
    }

    private static boolean isPassableDoorLike(BlockState state) {
        // Doors/fence gates may have collision shapes depending on state; allow replacement/empty check to handle most.
        // This keeps logic conservative.
        return false;
    }

    private static boolean isSafeSupport(Level level, BlockPos pos, BlockState state) {
        if (state == null) return false;
        if (!state.getFluidState().isEmpty()) return false;
        if (isDangerous(level, pos, state)) return false;
        // Need a solid-ish support. Collision shape non-empty is a good proxy.
        if (!state.getCollisionShape(level, pos).isEmpty()) return true;
        // Allow climbable/replaceable? no, not safe as floor.
        return false;
    }

    private static boolean isDangerous(Level level, BlockPos pos, BlockState state) {
        if (state == null) return true;
        if (state.is(Blocks.LAVA) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.WITHER_ROSE)
                || state.is(Blocks.POWDER_SNOW)) {
            return true;
        }
        // Avoid obvious void proximity.
        if (pos.getY() <= level.getMinBuildHeight()) return true;
        // Avoid open fluid as dangerous cell.
        if (!state.getFluidState().isEmpty()) {
            // any fluid is unsafe for this simple navigator
            return true;
        }
        return false;
    }

    private static int heuristic(BlockPos a, Set<BlockPos> goals) {
        int best = Integer.MAX_VALUE;
        for (BlockPos g : goals) {
            int d = Math.abs(a.getX() - g.getX()) + Math.abs(a.getY() - g.getY()) + Math.abs(a.getZ() - g.getZ());
            if (d < best) best = d;
        }
        return best * 10;
    }

    private static int manhattan2d(BlockPos a, BlockPos b) {
        return Math.abs(a.getX() - b.getX()) + Math.abs(a.getZ() - b.getZ());
    }

    private static List<BlockPos> reconstruct(Node goal) {
        ArrayList<BlockPos> out = new ArrayList<>();
        Node cur = goal;
        while (cur != null) {
            out.add(0, cur.pos.immutable());
            cur = cur.parent;
        }
        // skip first node if it's current position
        if (!out.isEmpty()) {
            return out;
        }
        return out;
    }

    private static final class Node {
        final BlockPos pos;
        final Node parent;
        final int g;
        final int f;
        final int depth;

        Node(BlockPos pos, Node parent, int g, int f, int depth) {
            this.pos = pos;
            this.parent = parent;
            this.g = g;
            this.f = f;
            this.depth = depth;
        }
    }

    private static final class Step {
        final BlockPos pos;
        final int cost;
        final boolean stepUp;

        Step(BlockPos pos, int cost, boolean stepUp) {
            this.pos = pos;
            this.cost = cost;
            this.stepUp = stepUp;
        }
    }
}

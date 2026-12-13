package com.example.speedtelly;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.util.*;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.gameevent.InputEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import org.lwjgl.input.Keyboard;

import java.util.LinkedList;
import java.util.Random;

@Mod(modid = "speedtelly", name = "Speed Telly Practice", version = "1.0", clientSideOnly = true)
public class SpeedTellyMod {

    // ===== Настройки =====
    private static final int START_CPS = 15;          // первые 4 блока
    private static final int MIN_CPS = 19;            // спид-телли
    private static final int MAX_CPS = 25;
    private static final float CLICK_ANGLE = 145F;    // пока поворот меньше - не кликаем
    private static final float TURN_SPEED = 1800F;    // градусов в секунду
    private static final double TAKEOFF = 0.25;       // точка прыжка от центра крайнего блока
    private static final double REACH = 4.5;

    private enum State { OFF, START_JUMP, RUN, AIR }

    private static final class Place {
        final BlockPos support;
        final EnumFacing face;
        Place(BlockPos support, EnumFacing face) { this.support = support; this.face = face; }
        BlockPos target() { return support.offset(face); }
    }

    private final Minecraft mc = Minecraft.getMinecraft();
    private final Random random = new Random();
    private final KeyBinding key = new KeyBinding("Speed Telly", Keyboard.KEY_R, "Speed Telly");
    private final LinkedList<Place> plan = new LinkedList<Place>();

    private State state = State.OFF;
    private EnumFacing dir;
    private float forwardYaw;
    private BlockPos origin;   // крайний блок стартовой платформы
    private BlockPos tip;      // последний запланированный блок
    private int column;        // расстояние tip от origin по горизонтали
    private int segment;       // 0 = четыре блока, дальше 3+1 / 4+1
    private int airTicks;
    private long nextClick;
    private long lastFrame;

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        ClientRegistry.registerKeyBinding(key);
        FMLCommonHandler.instance().bus().register(this);
    }

    @SubscribeEvent
    public void onKey(InputEvent.KeyInputEvent event) {
        if (!key.isPressed()) return;
        if (state != State.OFF) stop("выключено");
        else start();
    }

    private void start() {
        EntityPlayerSP p = mc.thePlayer;
        if (p == null) return;
        if (!mc.isSingleplayer()) { say("работает только в одиночном мире"); return; }
        if (!p.onGround || !holdBlocks()) { say("встаньте на землю и возьмите блоки"); return; }

        dir = p.getHorizontalFacing();
        forwardYaw = dir.getHorizontalIndex() * 90F;

        BlockPos pos = new BlockPos(p.posX, p.posY - 0.5, p.posZ);
        if (mc.theWorld.isAirBlock(pos)) { say("под ногами нет блока"); return; }
        int steps = 0;
        while (steps < 8 && !mc.theWorld.isAirBlock(pos.offset(dir))) {
            pos = pos.offset(dir);
            steps++;
        }
        origin = tip = pos;
        column = 0;
        segment = 0;
        plan.clear();

        double toEdge = -progress();
        if (toEdge < 2.0 || toEdge > 4.8) {
            say("встаньте примерно в 4 блоках от края лицом к краю");
            return;
        }
        state = State.START_JUMP;
        airTicks = 0;
        lastFrame = System.nanoTime();
        say("старт");
    }

    // ===== Движение: 20 раз в секунду =====
    @SubscribeEvent
    public void onTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START || state == State.OFF) return;
        EntityPlayerSP p = mc.thePlayer;
        if (p == null || mc.theWorld == null || mc.currentScreen != null || !mc.isSingleplayer()) {
            stop("прервано");
            return;
        }
        if (p.posY < origin.getY() - 1) { stop("падение"); return; }
        if (!holdBlocks()) { stop("кончились блоки"); return; }

        boolean jump = false;

        switch (state) {
            case START_JUMP:
                if (p.onGround && airTicks > 2) {
                    state = State.RUN;
                    move(1);
                } else if (p.onGround) {
                    move(1);
                    jump = true;
                } else {
                    airTicks++;
                    move(airControl(0.15, origin.getY() + 1));
                }
                break;

            case RUN:
                move(1);
                boolean facing = Math.abs(diff(forwardYaw)) < 20F;
                if (p.onGround && facing && progress() >= column + TAKEOFF) {
                    planSegment();
                    jump = true;
                    state = State.AIR;
                    airTicks = 0;
                }
                break;

            case AIR:
                airTicks++;
                if (p.onGround && airTicks > 2) {
                    if (!plan.isEmpty()) { stop("не успел поставить блоки"); return; }
                    state = State.RUN;
                    move(1);
                } else {
                    move(airControl(column + 0.1, tip.getY() + 1));
                }
                break;

            default:
                break;
        }
        press(mc.gameSettings.keyBindJump, jump);
    }

    private void planSegment() {
        int length;
        boolean up;
        if (segment == 0) { length = 4; up = false; }
        else { length = (segment % 2 == 1) ? 3 : 4; up = true; }   // 3+1, 4+1, 3+1...
        segment++;

        for (int i = 0; i < length; i++) {
            plan.add(new Place(tip, dir));
            tip = tip.offset(dir);
            column++;
        }
        if (up) {
            plan.add(new Place(tip, EnumFacing.UP));
            tip = tip.up();
        }
        nextClick = 0;
    }

    /** 1 = разгоняться, -1 = тормозить, 0 = лететь по инерции. */
    private int airControl(double target, double landY) {
        EntityPlayerSP p = mc.thePlayer;
        double y = p.posY, vy = p.motionY;
        double v = p.motionX * dir.getFrontOffsetX() + p.motionZ * dir.getFrontOffsetZ();
        double s = progress();
        for (int i = 0; i < 30; i++) {
            y += vy;
            s += v;
            vy = (vy - 0.08) * 0.98;
            v *= 0.91;
            if (vy < 0 && y <= landY) break;
        }
        if (s < target - 0.15) return 1;
        if (s > target + 0.15) return -1;
        return 0;
    }

    /** Нажимает WASD с учётом того, куда сейчас смотрит игрок. */
    private void move(int along) {
        EntityPlayerSP p = mc.thePlayer;
        double dx = dir.getFrontOffsetX(), dz = dir.getFrontOffsetZ();
        double lateral = (p.posX - origin.getX() - 0.5) * -dz + (p.posZ - origin.getZ() - 0.5) * dx;
        double fix = Math.abs(lateral) > 0.1 ? MathHelper.clamp_double(lateral * 4, -1, 1) : 0;

        double wx = dx * along + dz * fix;
        double wz = dz * along - dx * fix;

        double rad = Math.toRadians(p.rotationYaw);
        double forward = -wx * Math.sin(rad) + wz * Math.cos(rad);
        double left = wx * Math.cos(rad) + wz * Math.sin(rad);

        press(mc.gameSettings.keyBindForward, forward > 0.4);
        press(mc.gameSettings.keyBindBack, forward < -0.4);
        press(mc.gameSettings.keyBindLeft, left > 0.4);
        press(mc.gameSettings.keyBindRight, left < -0.4);
        press(mc.gameSettings.keyBindSprint, forward > 0.4);
        if (forward > 0.4) p.setSprinting(true);
    }

    // ===== Поворот и клики: каждый кадр =====
    @SubscribeEvent
    public void onFrame(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START || state == State.OFF) return;
        if (mc.thePlayer == null || mc.theWorld == null || mc.currentScreen != null) return;

        long now = System.nanoTime();
        float dt = Math.min((now - lastFrame) / 1.0e9F, 0.05F);
        lastFrame = now;

        // выкидываем уже поставленные блоки
        while (!plan.isEmpty() && !mc.theWorld.isAirBlock(plan.getFirst().target())) {
            plan.removeFirst();
        }

        if (state != State.AIR || plan.isEmpty() || airTicks < 1) {
            rotate(forwardYaw, 10F, dt);
            return;
        }

        Place next = plan.getFirst();
        Vec3 eyes = mc.thePlayer.getPositionEyes(1.0F);
        Vec3 point = faceCenter(next);
        double ahead = (eyes.xCoord - point.xCoord) * next.face.getFrontOffsetX()
                     + (eyes.yCoord - point.yCoord) * next.face.getFrontOffsetY()
                     + (eyes.zCoord - point.zCoord) * next.face.getFrontOffsetZ();

        if (ahead <= 0.02) {
            rotate(forwardYaw + 180F, 75F, dt);
            return;
        }

        double x = point.xCoord - eyes.xCoord;
        double y = point.yCoord - eyes.yCoord;
        double z = point.zCoord - eyes.zCoord;
        float yaw = (float) (Math.atan2(z, x) * 180 / Math.PI) - 90F;
        float pitch = (float) -(Math.atan2(y, Math.sqrt(x * x + z * z)) * 180 / Math.PI);
        rotate(yaw, pitch, dt);

        // во время поворота не кликаем
        if (Math.abs(diff(forwardYaw)) < CLICK_ANGLE) return;
        if (now < nextClick) return;

        int cps = segment == 1 ? START_CPS : MIN_CPS + random.nextInt(MAX_CPS - MIN_CPS + 1);
        nextClick = now + 1000000000L / cps;
        click(next);
    }

    private void click(Place place) {
        EntityPlayerSP p = mc.thePlayer;
        Vec3 eyes = p.getPositionEyes(1.0F);
        float yr = -p.rotationYaw * 0.017453292F - (float) Math.PI;
        float pr = -p.rotationPitch * 0.017453292F;
        double cp = -MathHelper.cos(pr);
        Vec3 look = new Vec3(MathHelper.sin(yr) * cp, MathHelper.sin(pr), MathHelper.cos(yr) * cp);
        Vec3 end = eyes.addVector(look.xCoord * REACH, look.yCoord * REACH, look.zCoord * REACH);

        MovingObjectPosition hit = mc.theWorld.rayTraceBlocks(eyes, end);
        if (hit == null || hit.typeOfHit != MovingObjectPosition.MovingObjectType.BLOCK) return;
        if (!hit.getBlockPos().equals(place.support) || hit.sideHit != place.face) return;

        ItemStack stack = p.getHeldItem();
        if (mc.playerController.onPlayerRightClick(p, mc.theWorld, stack,
                place.support, place.face, hit.hitVec)) {
            p.swingItem();
            if (stack.stackSize <= 0) p.inventory.mainInventory[p.inventory.currentItem] = null;
        }
    }

    // ===== Вспомогательное =====
    private Vec3 faceCenter(Place pl) {
        BlockPos b = pl.support;
        return new Vec3(b.getX() + 0.5 + pl.face.getFrontOffsetX() * 0.5,
                        b.getY() + 0.5 + pl.face.getFrontOffsetY() * 0.5,
                        b.getZ() + 0.5 + pl.face.getFrontOffsetZ() * 0.5);
    }

    /** Насколько игрок ушёл вперёд от центра origin. */
    private double progress() {
        return (mc.thePlayer.posX - origin.getX() - 0.5) * dir.getFrontOffsetX()
             + (mc.thePlayer.posZ - origin.getZ() - 0.5) * dir.getFrontOffsetZ();
    }

    private float diff(float yaw) {
        return MathHelper.wrapAngleTo180_float(mc.thePlayer.rotationYaw - yaw);
    }

    private void rotate(float yaw, float pitch, float dt) {
        EntityPlayerSP p = mc.thePlayer;
        float max = TURN_SPEED * dt;
        p.rotationYaw += MathHelper.clamp_float(
                MathHelper.wrapAngleTo180_float(yaw - p.rotationYaw), -max, max);
        p.rotationPitch += MathHelper.clamp_float(pitch - p.rotationPitch, -max, max);
        p.prevRotationYaw = p.rotationYaw;
        p.prevRotationPitch = p.rotationPitch;
    }

    private boolean holdBlocks() {
        EntityPlayerSP p = mc.thePlayer;
        ItemStack held = p.getHeldItem();
        if (held != null && held.getItem() instanceof ItemBlock) return true;
        for (int i = 0; i < 9; i++) {
            ItemStack s = p.inventory.mainInventory[i];
            if (s != null && s.getItem() instanceof ItemBlock) {
                p.inventory.currentItem = i;
                return true;
            }
        }
        return false;
    }

    private void press(KeyBinding bind, boolean down) {
        KeyBinding.setKeyBindState(bind.getKeyCode(), down);
    }

    private void stop(String reason) {
        state = State.OFF;
        plan.clear();
        press(mc.gameSettings.keyBindForward, false);
        press(mc.gameSettings.keyBindBack, false);
        press(mc.gameSettings.keyBindLeft, false);
        press(mc.gameSettings.keyBindRight, false);
        press(mc.gameSettings.keyBindJump, false);
        press(mc.gameSettings.keyBindSprint, false);
        say(reason);
    }

    private void say(String text) {
        if (mc.thePlayer != null) {
            mc.thePlayer.addChatMessage(new ChatComponentText("[SpeedTelly] " + text));
        }
    }
}

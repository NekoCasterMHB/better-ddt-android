package com.betterddt.mobile;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 账号存储（M1 先用 SharedPreferences；后续换 Keystore 加密的文件存储）。
 * 字段与桌面版一致：platform / user / pass / serverId / note / autoPass / lastUsed
 */
public class AccountStore
{
    public static class Account
    {
        public String id = UUID.randomUUID().toString();
        public String platform = "7road经典";
        public String user = "";
        public String pass = "";
        public String serverId = "100001";
        public String serverName = "";
        public String note = "";
        public boolean autoPass = false;
        /** 回合开始时的行为：switch=切换到此标签，pass=发送 P 过回合 */
        public String turnAction = "switch";
        /** 该标签是否静音 */
        public boolean muted = false;
        public long lastUsed = 0;

        public String display()
        {
            String n = (note == null || note.isEmpty()) ? user : note;
            String srv = (serverName == null || serverName.isEmpty()) ? serverId : serverName;
            return n + "  ·  " + platform + "  ·  " + srv;
        }
    }

    private final SharedPreferences prefs;

    public AccountStore(Context ctx)
    {
        prefs = ctx.getSharedPreferences("accounts", Context.MODE_PRIVATE);
    }

    public List<Account> list()
    {
        List<Account> out = new ArrayList<>();
        try
        {
            JSONArray arr = new JSONArray(prefs.getString("list", "[]"));
            for (int i = 0; i < arr.length(); i++)
            {
                JSONObject o = arr.getJSONObject(i);
                Account a = new Account();
                a.id = o.optString("id", a.id);
                a.platform = o.optString("platform", a.platform);
                a.user = o.optString("user", "");
                a.pass = o.optString("pass", "");
                a.serverId = o.optString("serverId", a.serverId);
                a.serverName = o.optString("serverName", "");
                a.note = o.optString("note", "");
                a.autoPass = o.optBoolean("autoPass", false);
                a.turnAction = o.optString("turnAction", a.autoPass ? "pass" : "switch");
                a.muted = o.optBoolean("muted", false);
                a.lastUsed = o.optLong("lastUsed", 0);
                out.add(a);
            }
        }
        catch (Exception ignored) {}
        return out;
    }

    public void saveAll(List<Account> accounts)
    {
        JSONArray arr = new JSONArray();
        try
        {
            for (Account a : accounts)
            {
                JSONObject o = new JSONObject();
                o.put("id", a.id);
                o.put("platform", a.platform);
                o.put("user", a.user);
                o.put("pass", a.pass);
                o.put("serverId", a.serverId);
                o.put("serverName", a.serverName);
                o.put("note", a.note);
                o.put("autoPass", a.autoPass);
                o.put("turnAction", a.turnAction);
                o.put("muted", a.muted);
                o.put("lastUsed", a.lastUsed);
                arr.put(o);
            }
        }
        catch (Exception ignored) {}
        prefs.edit().putString("list", arr.toString()).apply();
    }

    public void upsert(Account account)
    {
        List<Account> all = list();
        boolean found = false;
        for (int i = 0; i < all.size(); i++)
        {
            if (all.get(i).id.equals(account.id))
            {
                all.set(i, account);
                found = true;
                break;
            }
        }
        if (!found) all.add(account);
        saveAll(all);
    }

    public void remove(String id)
    {
        List<Account> all = list();
        for (int i = all.size() - 1; i >= 0; i--)
        {
            if (all.get(i).id.equals(id)) all.remove(i);
        }
        saveAll(all);
    }

    public void setAutoPass(String id, boolean on)
    {
        for (Account a : list())
        {
            if (a.id.equals(id))
            {
                a.autoPass = on;
                break;
            }
        }
        List<Account> all = list();
        for (Account a : all)
        {
            if (a.id.equals(id)) a.autoPass = on;
        }
        saveAll(all);
    }

    // ---- 全局设置 ----
    /** 一次性把历史版本误开的托管全部关掉（v1） */
    public void resetAutoPassOnce()
    {
        if (prefs.getBoolean("autoPassReset_v1", false)) return;
        List<Account> all = list();
        boolean changed = false;
        for (Account a : all)
        {
            if (a.autoPass || !"switch".equals(a.turnAction))
            {
                a.autoPass = false;
                a.turnAction = "switch";
                changed = true;
            }
        }
        if (changed) saveAll(all);
        prefs.edit().putBoolean("autoPassReset_v1", true).apply();
    }

    public void setTurnAction(String accountId, String action)
    {
        List<Account> all = list();
        for (Account a : all)
        {
            if (a.id.equals(accountId))
            {
                a.turnAction = action;
                a.autoPass = "pass".equals(action);
                break;
            }
        }
        saveAll(all);
    }

    /** 一次性修正：把遥控模式恢复成按键、开炮点恢复默认（v2） */
    public void resetRemoteOnce()
    {
        if (prefs.getBoolean("remoteReset_v2", false)) return;
        prefs.edit()
            .putString("remoteMode", "key")
            .putString("remoteKey", "Space")
            .putInt("fireX", 500)
            .putInt("fireY", 520)
            .putBoolean("remoteReset_v2", true)
            .apply();
    }

    public boolean autoSwitchOnTurn()
    {
        return prefs.getBoolean("autoSwitchOnTurn", true);
    }

    public void setAutoSwitchOnTurn(boolean on)
    {
        prefs.edit().putBoolean("autoSwitchOnTurn", on).apply();
    }

    public String fitMode()
    {
        return prefs.getString("fitMode", "contain");
    }

    public void setFitMode(String mode)
    {
        prefs.edit().putString("fitMode", mode).apply();
    }

    // ---- 语音聊天输入（本地 sherpa-onnx / SenseVoice）----
    // ---- 快捷出招（战斗仪表盘）----
    public static class Move
    {
        public String id = UUID.randomUUID().toString();
        public String seq = "";
    }

    public List<Move> listMoves()
    {
        List<Move> out = new ArrayList<>();
        try
        {
            JSONArray arr = new JSONArray(prefs.getString("moves", "[]"));
            for (int i = 0; i < arr.length(); i++)
            {
                JSONObject o = arr.getJSONObject(i);
                Move m = new Move();
                m.id = o.optString("id", m.id);
                m.seq = o.optString("seq", "");
                if (!m.seq.isEmpty()) out.add(m);
            }
        }
        catch (Exception ignored) {}
        return out;
    }

    /** 一次性内置一条默认出招「12」；同时清掉旧版调试用的 1234 */
    public void seedMovesOnce()
    {
        if (prefs.getBoolean("movesSeeded12v2", false)) return;
        for (Move m : listMoves())
        {
            if ("1234".equals(m.seq)) removeMove(m.id);
        }
        if (listMoves().isEmpty()) saveMove(null, "12");
        prefs.edit().putBoolean("movesSeeded12v2", true).apply();
    }

    /** id 为空则新增；否则更新对应招式 */
    public void saveMove(String id, String seq)
    {
        List<Move> all = listMoves();
        boolean found = false;
        for (Move m : all)
        {
            if (id != null && m.id.equals(id))
            {
                m.seq = seq;
                found = true;
                break;
            }
        }
        if (!found)
        {
            Move m = new Move();
            if (id != null && !id.isEmpty()) m.id = id;
            m.seq = seq;
            all.add(m);
        }
        saveMoves(all);
    }

    public void removeMove(String id)
    {
        List<Move> all = listMoves();
        for (int i = all.size() - 1; i >= 0; i--)
        {
            if (all.get(i).id.equals(id)) all.remove(i);
        }
        saveMoves(all);
    }

    private void saveMoves(List<Move> all)
    {
        JSONArray arr = new JSONArray();
        try
        {
            for (Move m : all)
            {
                JSONObject o = new JSONObject();
                o.put("id", m.id);
                o.put("seq", m.seq);
                arr.put(o);
            }
        }
        catch (Exception ignored) {}
        prefs.edit().putString("moves", arr.toString()).apply();
    }

    /** 语音输入总开关：关闭后右侧「语音」入口不工作 */
    // ---- 战斗 UI 自定义布局 ----

    /** 战斗 UI 布局 JSON：{"builtins":{id:[x,y]},"custom":[{...}]} */
    public String battleUiLayout()
    {
        return prefs.getString("battleUiLayout", "");
    }

    public void setBattleUiLayout(String json)
    {
        prefs.edit().putString("battleUiLayout", json == null ? "" : json).apply();
    }

    public int battleUiLayoutVer()
    {
        return prefs.getInt("battleUiLayoutVer", 0);
    }

    public void setBattleUiLayoutVer(int ver)
    {
        prefs.edit().putInt("battleUiLayoutVer", ver).apply();
    }

    // ---- 后台保活 ----

    /** 切后台时自动进入悬浮小窗（PiP），避免 WebView 被系统冻结导致断线 */
    public boolean pipEnabled()
    {
        return prefs.getBoolean("pipEnabled", true);
    }

    public void setPipEnabled(boolean on)
    {
        prefs.edit().putBoolean("pipEnabled", on).apply();
    }

    /** 悬浮小窗时静音（默认关闭） */
    public boolean pipMute()
    {
        return prefs.getBoolean("pipMute", false);
    }

    public void setPipMute(boolean on)
    {
        prefs.edit().putBoolean("pipMute", on).apply();
    }

    /** 首次启动的省电策略引导是否已展示 */
    public boolean batteryGuideShown()
    {
        return prefs.getBoolean("batteryGuideShown", false);
    }

    public void setBatteryGuideShown(boolean on)
    {
        prefs.edit().putBoolean("batteryGuideShown", on).apply();
    }

    public boolean voiceEnabled()
    {
        return prefs.getBoolean("voiceEnabled", true);
    }

    public void setVoiceEnabled(boolean on)
    {
        prefs.edit().putBoolean("voiceEnabled", on).apply();
    }

    /** 屏蔽游戏输入法：点聊天框只聚焦、不弹键盘（语音/注入填字用）；默认开 */
    public boolean blockGameIme()
    {
        return prefs.getBoolean("blockGameIme", true);
    }

    public void setBlockGameIme(boolean on)
    {
        prefs.edit().putBoolean("blockGameIme", on).apply();
    }

    /** 轮到出手时自动展开快捷出招列表；默认关 */
    public boolean autoExpandMoves()
    {
        return prefs.getBoolean("autoExpandMoves", false);
    }

    public void setAutoExpandMoves(boolean on)
    {
        prefs.edit().putBoolean("autoExpandMoves", on).apply();
    }

    // ---- 蓝牙遥控器（拍照键）----
    public boolean remoteEnabled()
    {
        return prefs.getBoolean("remoteEnabled", false);
    }

    public void setRemoteEnabled(boolean on)
    {
        prefs.edit().putBoolean("remoteEnabled", on).apply();
    }

    /** key=派发游戏按键；tap=点击屏幕坐标 */
    public String remoteMode()
    {
        return prefs.getString("remoteMode", "key");
    }

    public void setRemoteMode(String m)
    {
        prefs.edit().putString("remoteMode", m).apply();
    }

    /** 派发的按键：Space / Enter / P */
    public String remoteKey()
    {
        return prefs.getString("remoteKey", "Space");
    }

    public void setRemoteKey(String k)
    {
        prefs.edit().putString("remoteKey", k).apply();
    }

    /** 开炮点击点（stage 1000x600 坐标） */
    public int fireX()
    {
        return prefs.getInt("fireX", 500);
    }

    public int fireY()
    {
        return prefs.getInt("fireY", 520);
    }

    public void setFirePoint(int x, int y)
    {
        prefs.edit().putInt("fireX", x).putInt("fireY", y).apply();
    }

    public int lastRemoteKeyCode()
    {
        return prefs.getInt("lastRemoteKeyCode", 0);
    }

    public void setLastRemoteKeyCode(int code)
    {
        prefs.edit().putInt("lastRemoteKeyCode", code).apply();
    }

    /** 首次启动时用内置测试账号播种，便于开发调试 */
    public void seedIfEmpty(Account seed)
    {
        if (!list().isEmpty()) return;
        List<Account> all = new ArrayList<>();
        all.add(seed);
        saveAll(all);
    }
}

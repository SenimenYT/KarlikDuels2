package ru.karlik.duels;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class KarlikDuels extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private final Map<UUID, Lobby> lobbies = new HashMap<>();
    private final Map<UUID, Invite> invites = new HashMap<>();
    private final Map<UUID, Selection> selections = new HashMap<>();
    private final Map<UUID, PlayerState> savedStates = new HashMap<>();
    private final Set<String> occupiedArenas = new HashSet<>();
    private final Map<UUID, Stats> stats = new HashMap<>();
    private File arenasFile, spawnsFile, statsFile;
    private YamlConfiguration arenas, spawns, statsYaml;
    private NamespacedKey duelItemKey, menuKey;
    private static final String KIT_MENU = "§8Выбор комплекта";
    private static final String MAP_MENU = "§8Выбор карты";
    private static final String ARENA_MENU = "§8Выбор арены";

    @Override public void onEnable() {
        saveDefaultConfig();
        duelItemKey = new NamespacedKey(this, "duel_item");
        menuKey = new NamespacedKey(this, "menu_key");
        arenasFile = new File(getDataFolder(), "arenas.yml");
        spawnsFile = new File(getDataFolder(), "spawns.yml");
        statsFile = new File(getDataFolder(), "stats.yml");
        createFile(arenasFile, "arenas.yml"); createFile(spawnsFile, "spawns.yml"); createFile(statsFile, "stats.yml");
        loadFiles();
        for (String command : List.of("lobby", "arena", "duel")) {
            PluginCommand c = getCommand(command);
            if (c != null) { c.setExecutor(this); c.setTabCompleter(this); }
        }
        getServer().getPluginManager().registerEvents(this, this);
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            new PlaceholderExpansion() {
                @Override public String getIdentifier() { return "karlikduels"; }
                @Override public String getAuthor() { return "KarlikSMP"; }
                @Override public String getVersion() { return KarlikDuels.this.getDescription().getVersion(); }
                @Override public boolean persist() { return true; }
                @Override public String onPlaceholderRequest(Player p, String params) {
                    if (p == null) return "0";
                    Stats s = stats.computeIfAbsent(p.getUniqueId(), k -> new Stats());
                    return switch (params.toLowerCase(Locale.ROOT)) {
                        case "kills" -> String.valueOf(s.kills);
                        case "deaths" -> String.valueOf(s.deaths);
                        default -> null;
                    };
                }
            }.register();
            getLogger().info("PlaceholderAPI placeholders registered.");
        } else getLogger().warning("PlaceholderAPI не найден: плейсхолдеры статистики TAB будут недоступны.");
        for (Player p : Bukkit.getOnlinePlayers()) giveDuelItem(p);
        getLogger().info("KarlikDuels 2.0.0 enabled.");
    }

    @Override public void onDisable() {
        for (Lobby lobby : new HashSet<>(lobbies.values())) closeLobby(lobby, false);
        saveFiles();
    }

    private void createFile(File f, String resource) {
        if (f.exists()) return;
        getDataFolder().mkdirs();
        try { saveResource(resource, false); } catch (IllegalArgumentException ex) { try { f.createNewFile(); } catch (IOException ignored) {} }
    }
    private void loadFiles() {
        arenas = YamlConfiguration.loadConfiguration(arenasFile);
        spawns = YamlConfiguration.loadConfiguration(spawnsFile);
        statsYaml = YamlConfiguration.loadConfiguration(statsFile);
        stats.clear();
        ConfigurationSection sec = statsYaml.getConfigurationSection("players");
        if (sec != null) for (String id : sec.getKeys(false)) {
            try { Stats s = new Stats(); s.kills = sec.getInt(id + ".kills"); s.deaths = sec.getInt(id + ".deaths"); stats.put(UUID.fromString(id), s); } catch (IllegalArgumentException ignored) {}
        }
    }
    private void saveFiles() {
        try {
            arenas.save(arenasFile); spawns.save(spawnsFile);
            statsYaml.set("players", null);
            for (var e : stats.entrySet()) { String p = "players." + e.getKey(); statsYaml.set(p + ".kills", e.getValue().kills); statsYaml.set(p + ".deaths", e.getValue().deaths); }
            statsYaml.save(statsFile);
        } catch (IOException ex) { getLogger().severe("Не удалось сохранить данные: " + ex.getMessage()); }
    }
    private String c(String s) { return ChatColor.translateAlternateColorCodes('&', s == null ? "" : s); }
    private String worldName() { return getConfig().getString("settings.duel-world", "DUELS"); }
    private boolean inDuelWorld(Player p) { return p.getWorld().getName().equalsIgnoreCase(worldName()); }
    private void tell(CommandSender s, String m) { s.sendMessage(c("&8[&#4E6DCCKarlikDuels&8] " + m)); }
    private boolean admin(CommandSender s) { if (s.hasPermission("karlikduels.admin") || s.hasPermission("karlikduels.arena")) return true; tell(s, "&cНедостаточно прав."); return false; }
    private ItemStack makeItem(Material mat, String name, String key) {
        ItemStack it = new ItemStack(mat); ItemMeta meta = it.getItemMeta();
        if (meta != null) { meta.setDisplayName(c(name)); if (key != null) meta.getPersistentDataContainer().set(menuKey, PersistentDataType.STRING, key); it.setItemMeta(meta); }
        return it;
    }
    private boolean isDuelItem(ItemStack it) { return it != null && it.hasItemMeta() && Objects.equals(it.getItemMeta().getPersistentDataContainer().get(duelItemKey, PersistentDataType.BYTE), (byte) 1); }
    private void removeDuelItem(Player p) { for (int i=0;i<p.getInventory().getSize();i++) if (isDuelItem(p.getInventory().getItem(i))) p.getInventory().setItem(i, null); }
    private void giveDuelItem(Player p) {
        if (!getConfig().getBoolean("settings.duel-item-give-on-join", true) || !inDuelWorld(p)) { removeDuelItem(p); return; }
        if (lobbies.containsKey(p.getUniqueId())) return;
        for (ItemStack it : p.getInventory().getContents()) if (isDuelItem(it)) return;
        ItemStack it = makeItem(Material.DIAMOND_SWORD, getConfig().getString("settings.duel-item-name", "&bДуэли"), null);
        ItemMeta m = it.getItemMeta(); m.getPersistentDataContainer().set(duelItemKey, PersistentDataType.BYTE, (byte)1); it.setItemMeta(m);
        p.getInventory().addItem(it);
    }
    @EventHandler public void onJoin(PlayerJoinEvent e) {
        Player p=e.getPlayer();
        PlayerState pending=savedStates.get(p.getUniqueId());
        if (pending != null && !lobbies.containsKey(p.getUniqueId())) { Bukkit.getScheduler().runTask(this, () -> restoreState(p, true)); }
        giveDuelItem(p);
    }
    @EventHandler public void onWorldChange(PlayerChangedWorldEvent e) {
        Lobby lobby=lobbies.get(e.getPlayer().getUniqueId());
        if(lobby!=null && !inDuelWorld(e.getPlayer())) { closeLobby(lobby,true); return; }
        giveDuelItem(e.getPlayer());
    }

    @EventHandler public void onInteract(PlayerInteractEvent e) {
        if (e.getHand()!=EquipmentSlot.HAND) return;
        ItemStack it=e.getItem(); if (it==null) return;
        if (isDuelItem(it) && (e.getAction()==Action.RIGHT_CLICK_AIR || e.getAction()==Action.RIGHT_CLICK_BLOCK)) {
            e.setCancelled(true); Player p=e.getPlayer();
            if (!inDuelWorld(p)) { removeDuelItem(p); return; }
            Lobby lobby=lobbies.get(p.getUniqueId());
            if (lobby==null) { tell(p,"&cСначала создай или прими лобби: &f/lobby Ник"); return; }
            if (!lobby.organizer.equals(p.getUniqueId())) { tell(p,"&eНастройки дуэли выбирает организатор."); return; }
            if (lobby.inFight) { tell(p,"&cВо время боя меню недоступно."); return; }
            openKitMenu(p);
        }
        if (it.getType()==Material.WOODEN_AXE && it.hasItemMeta() && "KarlikDuels Wand".equals(it.getItemMeta().getDisplayName())) {
            Selection s=selections.computeIfAbsent(e.getPlayer().getUniqueId(),k->new Selection());
            if (e.getAction()==Action.LEFT_CLICK_BLOCK && e.getClickedBlock()!=null) { e.setCancelled(true); s.pos1=e.getClickedBlock().getLocation(); tell(e.getPlayer(),"&aТочка 1: &f"+loc(s.pos1)); }
            if (e.getAction()==Action.RIGHT_CLICK_BLOCK && e.getClickedBlock()!=null) { e.setCancelled(true); s.pos2=e.getClickedBlock().getLocation(); tell(e.getPlayer(),"&aТочка 2: &f"+loc(s.pos2)); }
        }
    }

    private void openKitMenu(Player p) {
        Inventory inv=Bukkit.createInventory(null,27,KIT_MENU); ConfigurationSection sec=getConfig().getConfigurationSection("kits");
        if(sec!=null){int slot=10; for(String key:sec.getKeys(false)){Material mat=Material.matchMaterial(sec.getString(key+".icon","DIAMOND_SWORD")); inv.setItem(slot++,makeItem(mat==null?Material.DIAMOND_SWORD:mat,sec.getString(key+".display-name",key),key)); if(slot>16)break;}}
        p.openInventory(inv);
    }
    private void openMapMenu(Player p) {
        Inventory inv=Bukkit.createInventory(null,27,MAP_MENU); ConfigurationSection sec=getConfig().getConfigurationSection("maps");
        if(sec!=null){int slot=10; for(String key:sec.getKeys(false)){Material mat=Material.matchMaterial(sec.getString(key+".icon","GRASS_BLOCK")); inv.setItem(slot++,makeItem(mat==null?Material.GRASS_BLOCK:mat,sec.getString(key+".display-name",key),key)); if(slot>16)break;}}
        p.openInventory(inv);
    }
    private void openArenaMenu(Player p) {
        Inventory inv=Bukkit.createInventory(null,54,ARENA_MENU); Lobby l=lobbies.get(p.getUniqueId()); if(l==null)return;
        ConfigurationSection sec=arenas.getConfigurationSection("arenas"); if(sec!=null){int slot=0; for(String key:sec.getKeys(false)){
            if(!Objects.equals(arenas.getString("arenas."+key+".map","default"),l.map))continue;
            boolean busy=occupiedArenas.contains(key); inv.setItem(slot++,makeItem(busy?Material.BARRIER:Material.IRON_SWORD,(busy?"&cЗанята: ":"&aСвободна: ")+key,key)); if(slot>=54)break;
        }} p.openInventory(inv);
    }
    @EventHandler public void onInventoryClick(InventoryClickEvent e) {
        if(!(e.getWhoClicked() instanceof Player p))return; String title=e.getView().getTitle();
        if(!title.equals(KIT_MENU)&&!title.equals(MAP_MENU)&&!title.equals(ARENA_MENU))return;
        e.setCancelled(true); if(e.getClickedInventory()==null || e.getClickedInventory()!=e.getView().getTopInventory())return;
        ItemStack it=e.getCurrentItem(); if(it==null||!it.hasItemMeta())return;
        String key=it.getItemMeta().getPersistentDataContainer().get(menuKey,PersistentDataType.STRING); if(key==null)return;
        Lobby l=lobbies.get(p.getUniqueId()); if(l==null||!l.organizer.equals(p.getUniqueId()))return;
        if(title.equals(KIT_MENU)){if(!getConfig().isConfigurationSection("kits."+key))return; l.kit=key; p.closeInventory(); openMapMenu(p);}
        else if(title.equals(MAP_MENU)){if(!getConfig().isConfigurationSection("maps."+key))return; l.map=key; p.closeInventory(); openArenaMenu(p);}
        else if(title.equals(ARENA_MENU)){if(occupiedArenas.contains(key)){tell(p,"&cЭта арена уже занята.");return;} if(!hasSpawns(key)){tell(p,"&cУ арены не настроены оба спавна.");return;} if(!Objects.equals(arenas.getString("arenas."+key+".map","default"),l.map))return; l.arena=key; p.closeInventory(); startRound(l);}
    }

    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args){
        return switch(command.getName().toLowerCase(Locale.ROOT)){
            case "lobby" -> lobbyCommand(sender,args);
            case "arena" -> arenaCommand(sender,args);
            case "duel" -> duelCommand(sender,args);
            default -> true;
        };
    }
    private boolean lobbyCommand(CommandSender sender,String[] a){
        if(!(sender instanceof Player p)){tell(sender,"&cКоманда доступна только игроку.");return true;}
        if(a.length==0){tell(p,"&e/lobby Ник, /lobby accept, /lobby deny, /lobby leave");return true;}
        if(isFighting(p.getUniqueId())){tell(p,"&cВо время дуэли команды запрещены.");return true;}
        switch(a[0].toLowerCase(Locale.ROOT)){
            case "accept" -> acceptInvite(p);
            case "deny" -> denyInvite(p);
            case "leave" -> {Lobby l=lobbies.get(p.getUniqueId()); if(l==null){tell(p,"&cТы не состоишь в лобби.");return true;} closeLobby(l,true);}
            case "new" -> {Lobby l=lobbies.get(p.getUniqueId()); if(l==null||!l.organizer.equals(p.getUniqueId())){tell(p,"&cНачать новую игру может только организатор.");return true;} if(l.inFight){tell(p,"&cДуэль ещё идёт.");return true;} startRound(l);}
            default -> sendInvite(p,a[0]);
        }
        return true;
    }
    private void sendInvite(Player from,String targetName){
        if(!inDuelWorld(from)){tell(from,"&cКоманда доступна только в мире "+worldName()+".");return;}
        if(lobbies.containsKey(from.getUniqueId())||invites.containsKey(from.getUniqueId())){tell(from,"&cТы уже состоишь в лобби или отправил приглашение.");return;}
        Player target=Bukkit.getPlayerExact(targetName);
        if(target==null){tell(from,"&cИгрок не найден или не в сети.");return;}
        if(target.equals(from)){tell(from,"&cНельзя пригласить самого себя.");return;}
        if(!inDuelWorld(target)){tell(from,"&cИгрок должен находиться в мире "+worldName()+".");return;}
        if(lobbies.containsKey(target.getUniqueId())||invites.containsKey(target.getUniqueId())){tell(from,"&cИгрок уже занят.");return;}
        Invite invite=new Invite(from.getUniqueId(),target.getUniqueId()); invites.put(target.getUniqueId(),invite); invites.put(from.getUniqueId(),invite);
        tell(from,"&aПриглашение отправлено игроку &f"+target.getName()+"&a. Оно действует 15 секунд.");
        target.sendMessage(Component.text(from.getName()+" приглашает тебя в лобби дуэлей. ",NamedTextColor.YELLOW)
                .append(Component.text("[ПРИНЯТЬ]",NamedTextColor.GREEN).clickEvent(ClickEvent.runCommand("/lobby accept")))
                .append(Component.text(" ",NamedTextColor.GRAY))
                .append(Component.text("[ОТКЛОНИТЬ]",NamedTextColor.RED).clickEvent(ClickEvent.runCommand("/lobby deny"))));
        invite.task=Bukkit.getScheduler().runTaskLater(this,()->expireInvite(invite),15L*20L);
    }
    private void acceptInvite(Player target){
        Invite in=invites.get(target.getUniqueId()); if(in==null||!in.target.equals(target.getUniqueId())){tell(target,"&cНет активного приглашения.");return;}
        Player organizer=Bukkit.getPlayer(in.organizer); if(organizer==null){expireInvite(in);tell(target,"&cПриглашение истекло.");return;}
        if(!inDuelWorld(target)||!inDuelWorld(organizer)){expireInvite(in);tell(target,"&cОба игрока должны быть в мире "+worldName()+".");return;}
        if(in.task!=null)in.task.cancel(); invites.remove(in.organizer); invites.remove(in.target);
        Lobby l=new Lobby(in.organizer,in.target); lobbies.put(l.organizer,l); lobbies.put(l.opponent,l);
        savedStates.put(l.organizer,new PlayerState(organizer)); savedStates.put(l.opponent,new PlayerState(target));
        tell(organizer,"&aИгрок "+target.getName()+" принял приглашение. Вы в лобби!"); tell(target,"&aТы присоединился к лобби игрока "+organizer.getName()+".");
        tell(organizer,"&eНажми на меч дуэлей, чтобы выбрать кит, карту и арену.");
    }
    private void denyInvite(Player target){Invite in=invites.get(target.getUniqueId());if(in==null||!in.target.equals(target.getUniqueId())){tell(target,"&cНет активного приглашения.");return;} Player o=Bukkit.getPlayer(in.organizer);clearInvite(in);tell(target,"&cТы отклонил приглашение.");if(o!=null)tell(o,"&c"+target.getName()+" отклонил приглашение.");}
    private void clearInvite(Invite in){if(in.task!=null)in.task.cancel();invites.remove(in.organizer);invites.remove(in.target);}
    private void expireInvite(Invite in){clearInvite(in);Player a=Bukkit.getPlayer(in.organizer),b=Bukkit.getPlayer(in.target);if(a!=null)tell(a,"&cПриглашение истекло.");if(b!=null)tell(b,"&cПриглашение истекло.");}

    private void startRound(Lobby l){
        Player a=Bukkit.getPlayer(l.organizer),b=Bukkit.getPlayer(l.opponent);
        if(a==null||b==null){closeLobby(l,true);return;}
        if(l.kit==null||l.map==null||l.arena==null){tell(a,"&cСначала выбери кит, карту и арену.");return;}
        Location s1=readLocation("spawns."+l.arena+".spawn1"),s2=readLocation("spawns."+l.arena+".spawn2");
        if(s1==null||s2==null){tell(a,"&cНе настроены спавны арены.");return;}
        if(occupiedArenas.contains(l.arena)&&!l.arena.equals(l.currentArena)){tell(a,"&cАрена занята.");return;}
        occupiedArenas.add(l.arena); l.currentArena=l.arena; l.postGame=false; l.round++;
        a.setGameMode(GameMode.SURVIVAL); b.setGameMode(GameMode.SURVIVAL);
        a.teleport(s1); b.teleport(s2);
        l.inFight=true; l.started=false;
        preparePlayer(a); preparePlayer(b);
        String kit=l.kit;
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(),"kit "+kit+" "+a.getName());
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(),"kit "+kit+" "+b.getName());
        tell(a,"&eДуэль начинается!"); tell(b,"&eДуэль начинается!");
        countdown(l, getConfig().getInt("settings.countdown-seconds",5));
    }
    private void preparePlayer(Player p){removeDuelItem(p);p.getInventory().clear();p.setHealth(p.getMaxHealth());p.setFoodLevel(20);p.setSaturation(20);p.setFireTicks(0);p.setFallDistance(0);p.setVelocity(new org.bukkit.util.Vector(0,0,0));}
    private void countdown(Lobby l,int seconds){
        if(!l.inFight)return;
        Player a=Bukkit.getPlayer(l.organizer),b=Bukkit.getPlayer(l.opponent);if(a==null||b==null){handleQuit(a==null?l.organizer:l.opponent);return;}
        if(seconds<=0){l.started=true; tell(a,"&aБой начался! У тебя 15 минут.");tell(b,"&aБой начался! У тебя 15 минут.");l.timer=Bukkit.getScheduler().runTaskLater(this,()->timeout(l),getConfig().getLong("settings.duel-time-minutes",15)*60L*20L);return;}
        tell(a,"&eСтарт через &f"+seconds+"...");tell(b,"&eСтарт через &f"+seconds+"...");
        Bukkit.getScheduler().runTaskLater(this,()->countdown(l,seconds-1),20L);
    }
    private void timeout(Lobby l){if(!l.inFight)return;Player a=Bukkit.getPlayer(l.organizer),b=Bukkit.getPlayer(l.opponent);addDeath(l.organizer);addDeath(l.opponent);if(a!=null)tell(a,"&cВремя вышло! Оба игрока проиграли.");if(b!=null)tell(b,"&cВремя вышло! Оба игрока проиграли.");closeLobby(l,true);}
    private void finishRound(Lobby l,UUID winner){
        if(!l.inFight)return; l.inFight=false;l.started=false;if(l.timer!=null)l.timer.cancel();
        UUID loser=winner.equals(l.organizer)?l.opponent:l.organizer; addKill(winner);addDeath(loser);
        Player w=Bukkit.getPlayer(winner),lo=Bukkit.getPlayer(loser);
        if(w!=null)tell(w,"&aТы победил! Противник теперь наблюдатель.");
        if(lo!=null){lo.setGameMode(GameMode.SPECTATOR);tell(lo,"&cТы проиграл. Режим наблюдателя.");}
        l.postGame=true;
        sendPostGameButtons(l);
    }
    private void sendPostGameButtons(Lobby l){
        for(UUID id:List.of(l.organizer,l.opponent)){Player p=Bukkit.getPlayer(id);if(p==null)continue;
            p.sendMessage(Component.text("Дуэль завершена. ",NamedTextColor.GOLD)
                    .append(Component.text("[Новая игра]",NamedTextColor.GREEN).clickEvent(ClickEvent.runCommand("/lobby new")))
                    .append(Component.text(" ",NamedTextColor.GRAY))
                    .append(Component.text("[Выйти]",NamedTextColor.RED).clickEvent(ClickEvent.runCommand("/lobby leave"))));
            if(!id.equals(l.organizer))tell(p,"&7Начать новую игру может только организатор.");
        }
    }
    private void closeLobby(Lobby l,boolean teleportExit){
        if(l.inFight&&l.timer!=null)l.timer.cancel();l.inFight=false;occupiedArenas.remove(l.currentArena);
        for(UUID id:List.of(l.organizer,l.opponent)){
            lobbies.remove(id); Player p=Bukkit.getPlayer(id);
            if(p!=null){restoreState(p,false);if(teleportExit){Location exit=exitLocation();if(exit!=null)p.teleport(exit);}giveDuelItem(p);tell(p,"&eЛобби закрыто.");}
        }
    }
    private Location exitLocation(){String world=getConfig().getString("settings.exit-spawn.world","DUELS");World w=Bukkit.getWorld(world);if(w==null){getLogger().warning("Мир точки выхода не найден: "+world);return null;}return new Location(w,getConfig().getDouble("settings.exit-spawn.x",38.907),getConfig().getDouble("settings.exit-spawn.y",-40),getConfig().getDouble("settings.exit-spawn.z",-40.970),(float)getConfig().getDouble("settings.exit-spawn.yaw",0),(float)getConfig().getDouble("settings.exit-spawn.pitch",0));}
    private void restoreState(Player p,boolean delayed){PlayerState st=savedStates.remove(p.getUniqueId());if(st==null)return;Runnable r=()->{p.getInventory().setContents(st.contents);p.getInventory().setArmorContents(st.armor);p.getInventory().setItemInOffHand(st.offhand);p.setExp(st.exp);p.setLevel(st.level);p.setFoodLevel(st.food);p.setSaturation(st.saturation);p.setHealth(Math.max(1,Math.min(st.health,p.getMaxHealth())));p.setGameMode(st.mode);p.setAllowFlight(st.allowFlight);p.setFlying(st.flying&&p.getAllowFlight());};if(delayed)Bukkit.getScheduler().runTask(this,r);else r.run();}
    private void addKill(UUID id){Stats s=stats.computeIfAbsent(id,k->new Stats());s.kills++;saveFiles();}
    private void addDeath(UUID id){Stats s=stats.computeIfAbsent(id,k->new Stats());s.deaths++;saveFiles();}

    @EventHandler public void onDamage(EntityDamageEvent e){if(!(e.getEntity() instanceof Player p))return;Lobby l=lobbies.get(p.getUniqueId());if(l==null||!l.inFight||!l.started)return;if(e.getFinalDamage()>=p.getHealth()){e.setCancelled(true);finishRound(l,l.other(p.getUniqueId()));}}
    @EventHandler public void onCommandPreprocess(PlayerCommandPreprocessEvent e){if(isFighting(e.getPlayer().getUniqueId())){e.setCancelled(true);tell(e.getPlayer(),"&cВо время дуэли запрещены все команды.");}}
    @EventHandler public void onQuit(PlayerQuitEvent e){UUID id=e.getPlayer().getUniqueId();Invite in=invites.get(id);if(in!=null)expireInvite(in);Lobby l=lobbies.get(id);if(l!=null){if(l.inFight)finishRound(l,l.other(id));else closeLobby(l,false);}}
    @EventHandler public void onMove(PlayerMoveEvent e){Lobby l=lobbies.get(e.getPlayer().getUniqueId());if(l==null||!l.inFight||!l.started||e.getTo()==null)return;if(!inside(e.getTo(),l.currentArena)){e.setTo(e.getFrom());tell(e.getPlayer(),"&cНельзя покидать территорию арены.");}}
    @EventHandler public void onTeleport(PlayerTeleportEvent e){Lobby l=lobbies.get(e.getPlayer().getUniqueId());if(l!=null&&l.inFight){e.setCancelled(true);}}
    @EventHandler public void onDrop(PlayerDropItemEvent e){if(isFighting(e.getPlayer().getUniqueId()))e.setCancelled(true);}
    @EventHandler public void onPickup(org.bukkit.event.entity.EntityPickupItemEvent e){if(e.getEntity() instanceof Player p&&isFighting(p.getUniqueId()))e.setCancelled(true);}
    @EventHandler public void onSwap(PlayerSwapHandItemsEvent e){if(isFighting(e.getPlayer().getUniqueId()))e.setCancelled(true);}
    private boolean isFighting(UUID id){Lobby l=lobbies.get(id);return l!=null&&l.inFight;}

    private boolean arenaCommand(CommandSender sender,String[] a){
        if(!admin(sender))return true;if(!(sender instanceof Player p)){tell(sender,"&cТолько игрок может использовать эту команду.");return true;}
        if(a.length==0){tell(p,"&e/arena wand, set <имя>, setspawn1 <имя>, setspawn2 <имя>, setmap <арена> <карта>, delete <имя>, list, info <имя>");return true;}
        switch(a[0].toLowerCase(Locale.ROOT)){
            case "wand"->{ItemStack w=new ItemStack(Material.WOODEN_AXE);ItemMeta m=w.getItemMeta();m.setDisplayName(c("&bKarlikDuels Wand"));w.setItemMeta(m);p.getInventory().addItem(w);tell(p,"&aЛКМ — точка 1, ПКМ — точка 2.");}
            case "set"->{if(a.length<2)return true;Selection s=selections.get(p.getUniqueId());if(s==null||s.pos1==null||s.pos2==null){tell(p,"&cСначала выдели две точки топором.");return true;}if(!s.pos1.getWorld().equals(s.pos2.getWorld())){tell(p,"&cТочки должны быть в одном мире.");return true;}String n=a[1].toLowerCase(Locale.ROOT);String path="arenas."+n;arenas.set(path+".world",s.pos1.getWorld().getName());arenas.set(path+".pos1",vec(s.pos1));arenas.set(path+".pos2",vec(s.pos2));ConfigurationSection mapSection=getConfig().getConfigurationSection("maps");String defaultMap=mapSection==null?"default":mapSection.getKeys(false).stream().findFirst().orElse("default");arenas.set(path+".map",defaultMap);saveFiles();tell(p,"&aАрена создана: "+n);}
            case "setspawn1","setspawn2"->{if(a.length<2)return true;String n=a[1].toLowerCase(Locale.ROOT);if(!arenas.contains("arenas."+n)){tell(p,"&cАрена не найдена.");return true;}saveLocation("spawns."+n+"."+(a[0].equalsIgnoreCase("setspawn1")?"spawn1":"spawn2"),p.getLocation());saveFiles();tell(p,"&aТочка появления сохранена.");}
            case "setmap"->{if(a.length<3)return true;String n=a[1].toLowerCase(Locale.ROOT),map=a[2].toLowerCase(Locale.ROOT);if(!arenas.contains("arenas."+n)||!getConfig().isConfigurationSection("maps."+map)){tell(p,"&cПроверь название арены и карты.");return true;}arenas.set("arenas."+n+".map",map);saveFiles();tell(p,"&aКарта арены изменена.");}
            case "delete"->{if(a.length<2)return true;String n=a[1].toLowerCase(Locale.ROOT);if(occupiedArenas.contains(n)){tell(p,"&cАрена сейчас занята.");return true;}arenas.set("arenas."+n,null);spawns.set("spawns."+n,null);saveFiles();tell(p,"&aАрена удалена.");}
            case "list"->{ConfigurationSection sec=arenas.getConfigurationSection("arenas");tell(p,"&eСписок арен:");if(sec!=null)for(String n:sec.getKeys(false))tell(p,"&7- "+n+" &8["+arenas.getString("arenas."+n+".map","default")+"] &f"+(occupiedArenas.contains(n)?"занята":"свободна"));}
            case "info"->{if(a.length<2)return true;String n=a[1].toLowerCase(Locale.ROOT);if(!arenas.contains("arenas."+n)){tell(p,"&cАрена не найдена.");return true;}tell(p,"&eАрена: &f"+n+" &eМир: &f"+arenas.getString("arenas."+n+".world")+" &eКарта: &f"+arenas.getString("arenas."+n+".map")+" &eСпавны: &f"+(hasSpawns(n)?"да":"нет"));}
            default->tell(p,"&e/arena wand, set, setspawn1, setspawn2, setmap, delete, list, info");
        }return true;
    }
    private boolean duelCommand(CommandSender s,String[] a){if(a.length>0&&a[0].equalsIgnoreCase("reload")){if(!s.hasPermission("karlikduels.admin")){tell(s,"&cНедостаточно прав.");return true;}reloadConfig();loadFiles();tell(s,"&aКонфигурации перезагружены.");return true;}tell(s,"&eИспользуй /lobby Ник для создания лобби.");return true;}

    private boolean hasSpawns(String n){return spawns.contains("spawns."+n+".spawn1")&&spawns.contains("spawns."+n+".spawn2");}
    private Location readLocation(String path){ConfigurationSection sec=spawns.getConfigurationSection(path);if(sec==null)return null;World w=Bukkit.getWorld(sec.getString("world",""));if(w==null)return null;List<Double> v=sec.getDoubleList("coords");if(v.size()<3)return null;return new Location(w,v.get(0),v.get(1),v.get(2),v.size()>3?v.get(3).floatValue():0,v.size()>4?v.get(4).floatValue():0);}
    private void saveLocation(String path,Location l){spawns.set(path+".world",l.getWorld().getName());spawns.set(path+".coords",vec(l));}
    private List<Double> vec(Location l){return Arrays.asList(l.getX(),l.getY(),l.getZ(),(double)l.getYaw(),(double)l.getPitch());}
    private String loc(Location l){return l.getWorld().getName()+" "+l.getBlockX()+" "+l.getBlockY()+" "+l.getBlockZ();}
    private boolean inside(Location loc,String arena){String world=arenas.getString("arenas."+arena+".world");if(loc.getWorld()==null||!loc.getWorld().getName().equals(world))return false;List<Double>a=arenas.getDoubleList("arenas."+arena+".pos1"),b=arenas.getDoubleList("arenas."+arena+".pos2");if(a.size()<3||b.size()<3)return false;return loc.getX()>=Math.min(a.get(0),b.get(0))&&loc.getX()<=Math.max(a.get(0),b.get(0))+1&&loc.getY()>=Math.min(a.get(1),b.get(1))&&loc.getY()<=Math.max(a.get(1),b.get(1))+1&&loc.getZ()>=Math.min(a.get(2),b.get(2))&&loc.getZ()<=Math.max(a.get(2),b.get(2))+1;}
    @Override public List<String> onTabComplete(CommandSender s,Command cmd,String alias,String[] a){if(cmd.getName().equalsIgnoreCase("lobby")&&a.length==1)return Arrays.asList("accept","deny","leave");if(cmd.getName().equalsIgnoreCase("arena")&&a.length==1)return Arrays.asList("wand","set","setspawn1","setspawn2","setmap","delete","list","info");if(cmd.getName().equalsIgnoreCase("duel")&&a.length==1)return List.of("reload");return Collections.emptyList();}

    private static final class Invite{final UUID organizer,target;BukkitTask task;Invite(UUID o,UUID t){organizer=o;target=t;}}
    private static final class Lobby{final UUID organizer,opponent;String kit,map,arena,currentArena;boolean inFight,started,postGame;int round;BukkitTask timer;Lobby(UUID o,UUID p){organizer=o;opponent=p;}UUID other(UUID id){return organizer.equals(id)?opponent:organizer;}}
    private static final class Selection{Location pos1,pos2;}
    private static final class Stats{int kills,deaths;}
    private static final class PlayerState{final ItemStack[] contents,armor;final ItemStack offhand;final float exp;final int level,food;final float saturation;final double health;final GameMode mode;final boolean allowFlight,flying;PlayerState(Player p){contents=p.getInventory().getContents().clone();armor=p.getInventory().getArmorContents().clone();offhand=p.getInventory().getItemInOffHand().clone();exp=p.getExp();level=p.getLevel();food=p.getFoodLevel();saturation=p.getSaturation();health=p.getHealth();mode=p.getGameMode();allowFlight=p.getAllowFlight();flying=p.isFlying();}}
}

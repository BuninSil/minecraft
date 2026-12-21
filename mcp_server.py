import json, sys, os, urllib.request, urllib.error, time, traceback
from pathlib import Path

BRIDGE_URL = os.environ.get("NEXUS_BUDDY_URL", "http://127.0.0.1:18765")
CONFIG_DIRS = [
    Path(os.environ.get("NEXUS_BUDDY_CONFIG_DIR", "")) if os.environ.get("NEXUS_BUDDY_CONFIG_DIR") else None,
    Path(os.environ.get("APPDATA", "")) / ".tlauncher" / "legacy" / "Minecraft" / "game" / "config",
    Path.home() / "AppData" / "Roaming" / ".tlauncher" / "legacy" / "Minecraft" / "game" / "config",
]

def read_props(path: Path) -> dict:
    out = {}
    try:
        for line in path.read_text(encoding="utf-8", errors="ignore").splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    except Exception:
        pass
    return out

def load_bridge_auth():
    token = os.environ.get("NEXUS_BUDDY_TOKEN", "").strip()
    url = os.environ.get("NEXUS_BUDDY_URL", "").strip()
    port = None
    for d in CONFIG_DIRS:
        if not d: continue
        p = d / "nexusbuddy-client.properties"
        if p.exists():
            props = read_props(p)
            if not token:
                token = props.get("pairing_token", "").strip()
            if not port:
                port = props.get("bridge_port", "").strip()
    base = url or BRIDGE_URL
    if port and base.rstrip('/').endswith(':18765'):
        base = base.rsplit(':',1)[0] + ':' + port
    return base.rstrip('/'), token

def http_json(method, path, body=None, timeout=10):
    base, token = load_bridge_auth()
    url = base + path
    data = None
    headers = {"Authorization": f"Bearer {token}", "Content-Type": "application/json"}
    if body is not None:
        data = json.dumps(body).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="ignore")
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="ignore")
        try:
            return {"ok": False, "status": e.code, "error": json.loads(raw)}
        except Exception:
            return {"ok": False, "status": e.code, "error": raw}
    except Exception as e:
        return {"ok": False, "error": f"{type(e).__name__}: {e}", "hint": "Is Minecraft running with NexusBuddy mod? Is bridge enabled?"}
    try:
        return json.loads(raw)
    except Exception:
        return {"ok": True, "raw": raw}

def get_state():
    return http_json("GET", "/state", timeout=10)

def do_action(action: dict):
    return http_json("POST", "/action", action, timeout=15)

def tool_result(obj, is_error=False):
    text = json.dumps(obj, ensure_ascii=False, indent=2)
    return {"content": [{"type": "text", "text": text}], "isError": bool(is_error)}

def ok(data):
    if isinstance(data, dict) and data.get("error") and data.get("ok") is False:
        return tool_result(data, True)
    return tool_result(data, False)

TOOLS = []

def add_tool(name, description, schema, handler):
    TOOLS.append({"name": name, "description": description, "inputSchema": schema, "handler": handler})

def no_props():
    return {"type":"object","properties":{},"additionalProperties": False}

def props(d, required=None):
    s = {"type":"object","properties":d,"additionalProperties": False}
    if required: s["required"] = required
    return s

# --- Perception tools ---

def t_get_player_state(a):
    s = get_state()
    if "error" in s and "inventory" not in s: return ok(s)
    return ok({
        "position": {"x": s.get("x"), "y": s.get("y"), "z": s.get("z")},
        "yaw": s.get("yaw"), "pitch": s.get("pitch"),
        "health": s.get("health"), "maxHealth": s.get("maxHealth"),
        "hunger": s.get("hunger"), "saturation": s.get("saturation"),
        "experienceLevel": s.get("experienceLevel"), "experienceProgress": s.get("experienceProgress"),
        "dimension": s.get("dimension"), "biome": s.get("biome"),
        "worldTime": s.get("worldTime"), "isRaining": s.get("isRaining"), "isThundering": s.get("isThundering"),
        "onGround": s.get("onGround"), "gameMode": s.get("gameMode"),
        "selectedSlot": s.get("selectedSlot"), "mainHand": s.get("mainHand"), "offHand": s.get("offHand"),
        "targetType": s.get("targetType"), "targetBlock": s.get("targetBlock"),
        "name": s.get("name"), "agent": s.get("agent"), "navigation": s.get("navigation"),
    })
add_tool("get_player_state","Get current player state (position, health, hunger, xp, dimension, biome, target, movement).",no_props(),t_get_player_state)

add_tool("get_coordinates","Get player coordinates and rotation.",no_props(), lambda a: ok({k:get_state().get(k) for k in ["x","y","z","yaw","pitch","dimension","onGround"]}))
add_tool("get_health","Get player health and max health.",no_props(), lambda a: ok({k:get_state().get(k) for k in ["health","maxHealth"]}))
add_tool("get_hunger","Get player hunger/saturation.",no_props(), lambda a: ok({k:get_state().get(k) for k in ["hunger","food","saturation"]}))
add_tool("get_experience","Get player XP level/progress.",no_props(), lambda a: ok({k:get_state().get(k) for k in ["experienceLevel","experienceProgress"]}))

def t_get_inventory(a):
    s=get_state(); return ok({"selectedSlot":s.get("selectedSlot"),"mainHand":s.get("mainHand"),"offHand":s.get("offHand"),"inventory":s.get("inventory"),"inventoryDetailed":s.get("inventoryDetailed")})
add_tool("get_inventory","Get player inventory contents.",no_props(),t_get_inventory)

add_tool("get_armor","Get equipped armor.",no_props(), lambda a: ok(get_state().get("armor",{})))
add_tool("get_equipment","Get main hand, offhand, and armor.",no_props(), lambda a: ok(get_state().get("equipment",{})))

def t_nearby_entities(a):
    s=get_state(); ents=s.get("nearbyEntities",[])
    t=a.get("type"); name=a.get("name"); maxd=a.get("max_distance")
    out=[]
    for e in ents:
        if t and t.lower() not in str(e.get("type","")).lower(): continue
        if name and name.lower() not in str(e.get("name","")).lower(): continue
        if maxd is not None and float(e.get("distance",9999))>float(maxd): continue
        out.append(e)
    return ok({"entities":out[:int(a.get("limit",40))]})
add_tool("get_nearby_entities","Get nearby entities (mobs/players/items).",props({
    "type":{"type":"string","description":"Filter by entity type id substring (e.g. minecraft:zombie)"},
    "name":{"type":"string","description":"Filter by entity name substring"},
    "max_distance":{"type":"number"},
    "limit":{"type":"integer"}
}),t_nearby_entities)

def t_nearby_blocks(a):
    s=get_state(); blocks=s.get("nearbyBlocks",[])
    q=(a.get("query") or a.get("id") or "").lower()
    out=[]
    for b in blocks:
        if q and q not in str(b.get("id","")).lower(): continue
        out.append(b)
    return ok({"blocks":out[:int(a.get("limit",250))]})
add_tool("get_nearby_blocks","Get nearby notable blocks around player (filtered).",props({
    "query":{"type":"string","description":"Filter by block id substring (e.g. iron_ore, chest, create:)"},
    "limit":{"type":"integer"}
}),t_nearby_blocks)

def t_inspect_block(a):
    return ok(do_action({"type":"inspect_block","x":int(a["x"]),"y":int(a["y"]),"z":int(a["z"])}))
add_tool("inspect_block","Inspect a block at coordinates.",props({"x":{"type":"integer"},"y":{"type":"integer"},"z":{"type":"integer"}},["x","y","z"]),t_inspect_block)

def t_inspect_entity(a):
    s=get_state(); ents=s.get("nearbyEntities",[])
    name=(a.get("name") or "").lower(); etype=(a.get("type") or "").lower()
    for e in ents:
        if name and name in str(e.get("name","")).lower(): return ok(e)
        if etype and etype in str(e.get("type","")).lower(): return ok(e)
    return ok({"error":"entity not found in nearby list","nearbyCount":len(ents)})
add_tool("inspect_entity","Find a nearby entity by name/type.",props({"name":{"type":"string"},"type":{"type":"string"}}),t_inspect_entity)

def t_surroundings(a):
    s=get_state()
    return ok({"position":{"x":s.get("x"),"y":s.get("y"),"z":s.get("z")},"dimension":s.get("dimension"),"biome":s.get("biome"),"weather":{"raining":s.get("isRaining"),"thundering":s.get("isThundering")},"worldTime":s.get("worldTime"),"nearbyBlocks":s.get("nearbyBlocks",[])[:120],"nearbyEntities":s.get("nearbyEntities",[])[:40]})
add_tool("get_surroundings","Get compact surroundings summary (nearby blocks/entities/biome/weather).",no_props(),t_surroundings)

add_tool("get_world_time","Get world time and weather.",no_props(), lambda a: ok({k:get_state().get(k) for k in ["worldTime","isRaining","isThundering"]}))
add_tool("get_weather","Get weather.",no_props(), lambda a: ok({k:get_state().get(k) for k in ["isRaining","isThundering"]}))
add_tool("get_biome","Get current biome.",no_props(), lambda a: ok({"biome":get_state().get("biome"),"dimension":get_state().get("dimension")}))
add_tool("get_current_dimension","Get current dimension.",no_props(), lambda a: ok({"dimension":get_state().get("dimension")}))
add_tool("get_target_block","Get the block the player is currently targeting.",no_props(), lambda a: ok(do_action({"type":"get_target_block"})))

def t_container(a):
    s=get_state(); return ok({"containerId":s.get("containerId"),"containerType":s.get("containerType"),"menuSlots":s.get("menuSlots",[])})
add_tool("get_container_contents","Get currently open container/menu slots.",no_props(),t_container)

def t_recipes(a):
    return ok(do_action({"type":"recipes","item":a.get("item",""),"limit":int(a.get("limit",10))}))
add_tool("get_available_recipes","Find crafting recipes for an item (or list recipes).",props({"item":{"type":"string","description":"Item id or name, e.g. minecraft:iron_ingot or iron_pickaxe"},"limit":{"type":"integer"}}),t_recipes)

# --- Control tools ---

def move_action(forward=0, strafe=0, jump=False, sprint=False, sneak=False, ticks=10):
    return {"type":"move","forward":forward,"strafe":strafe,"jump":jump,"sprint":sprint,"sneak":sneak,"ticks":ticks}

add_tool("move_forward","Move forward for N ticks.",props({"ticks":{"type":"integer"},"sprint":{"type":"boolean"},"jump":{"type":"boolean"}}), lambda a: ok(do_action(move_action(forward=1,sprint=bool(a.get("sprint")),jump=bool(a.get("jump")),ticks=int(a.get("ticks",10))))))
add_tool("move_backward","Move backward for N ticks.",props({"ticks":{"type":"integer"}}), lambda a: ok(do_action(move_action(forward=-1,ticks=int(a.get("ticks",10))))))
add_tool("move_left","Strafe left for N ticks.",props({"ticks":{"type":"integer"}}), lambda a: ok(do_action(move_action(strafe=-1,ticks=int(a.get("ticks",10))))))
add_tool("move_right","Strafe right for N ticks.",props({"ticks":{"type":"integer"}}), lambda a: ok(do_action(move_action(strafe=1,ticks=int(a.get("ticks",10))))))
add_tool("jump","Jump (optionally while moving).",props({"ticks":{"type":"integer"},"forward":{"type":"number"}}), lambda a: ok(do_action(move_action(forward=float(a.get("forward",0)),jump=True,ticks=int(a.get("ticks",5))))))
add_tool("sneak","Sneak/crouch for N ticks.",props({"ticks":{"type":"integer"},"forward":{"type":"number"}}), lambda a: ok(do_action(move_action(forward=float(a.get("forward",0)),sneak=True,ticks=int(a.get("ticks",10))))))
add_tool("sprint","Sprint forward for N ticks.",props({"ticks":{"type":"integer"},"jump":{"type":"boolean"}}), lambda a: ok(do_action(move_action(forward=1,sprint=True,jump=bool(a.get("jump")),ticks=int(a.get("ticks",10))))))
add_tool("stop_movement","Stop all movement and navigation.",no_props(), lambda a: ok(do_action({"type":"stop"})))

add_tool("look_at","Look at yaw/pitch or at block coordinates.",props({"yaw":{"type":"number"},"pitch":{"type":"number"},"x":{"type":"number"},"y":{"type":"number"},"z":{"type":"number"}}), lambda a: ok(do_action({"type":"look","yaw":a.get("yaw"),"pitch":a.get("pitch"),"x":a.get("x"),"y":a.get("y"),"z":a.get("z")})))
add_tool("rotate_camera","Rotate camera to yaw/pitch.",props({"yaw":{"type":"number"},"pitch":{"type":"number"}},["yaw","pitch"]), lambda a: ok(do_action({"type":"look","yaw":a.get("yaw"),"pitch":a.get("pitch")})))

add_tool("move_to","Navigate to coordinates using local pathfinding.",props({"x":{"type":"integer"},"y":{"type":"integer"},"z":{"type":"integer"}},["x","y","z"]), lambda a: ok(do_action({"type":"navigate_to","x":int(a["x"]),"y":int(a["y"]),"z":int(a["z"])})))
add_tool("follow_path","Alias of move_to for a path target (single target point).",props({"x":{"type":"integer"},"y":{"type":"integer"},"z":{"type":"integer"}},["x","y","z"]), lambda a: ok(do_action({"type":"navigate_to","x":int(a["x"]),"y":int(a["y"]),"z":int(a["z"])})))
add_tool("follow_player","Follow a named player.",props({"name":{"type":"string"}},["name"]), lambda a: ok(do_action({"type":"follow_player","name":a["name"]})))

add_tool("interact","Use/interact (right click).",props({"ticks":{"type":"integer"}}), lambda a: ok(do_action({"type":"use","ticks":int(a.get("ticks",1))})))
add_tool("attack","Attack/swing (left click).",props({"ticks":{"type":"integer"}}), lambda a: ok(do_action({"type":"attack","ticks":int(a.get("ticks",1))})))
add_tool("use_item","Use held item / right click for N ticks.",props({"ticks":{"type":"integer"}}), lambda a: ok(do_action({"type":"use","ticks":int(a.get("ticks",1))})))
add_tool("break_block","Break a block at coordinates (navigates/looks/mines).",props({"x":{"type":"integer"},"y":{"type":"integer"},"z":{"type":"integer"}},["x","y","z"]), lambda a: ok(do_action({"type":"mine_block","x":int(a["x"]),"y":int(a["y"]),"z":int(a["z"])})))
add_tool("place_block","Place a block at coordinates.",props({"x":{"type":"integer"},"y":{"type":"integer"},"z":{"type":"integer"},"item":{"type":"string"},"face":{"type":"string"}},["x","y","z"]), lambda a: ok(do_action({k:v for k,v in {"type":"place_block","x":int(a["x"]),"y":int(a["y"]),"z":int(a["z"]),"item":a.get("item"),"face":a.get("face")}.items() if v is not None})))

add_tool("equip_item","Equip item by slot index (from inventory).",props({"slot":{"type":"integer"},"target":{"type":"string"}},["slot"]), lambda a: ok(do_action({"type":"equip","slot":int(a["slot"]),"target":a.get("target","hand")})))
add_tool("drop_item","Drop item from slot.",props({"slot":{"type":"integer"},"all":{"type":"boolean"}},["slot"]), lambda a: ok(do_action({"type":"drop","slot":int(a["slot"]),"all":bool(a.get("all",False))})))
add_tool("pickup_item","Attempt to pick up nearby items by moving briefly toward them (best-effort).",props({"radius":{"type":"number"}}), lambda a: ok({"note":"pickup is automatic in Minecraft when close; use get_nearby_entities + move_to to approach item entities","nearbyItems":[e for e in get_state().get("nearbyEntities",[]) if "item" in str(e.get("type","")).lower()]}))

add_tool("open_inventory","Open local inventory screen (client-side).",no_props(), lambda a: ok(do_action({"type":"open_inventory"})))
add_tool("close_inventory","Close current screen/container.",no_props(), lambda a: ok(do_action({"type":"close_container"})))
add_tool("open_container","Open/interact with targeted container (use on looked-at block).",props({"x":{"type":"number"},"y":{"type":"number"},"z":{"type":"number"}}), lambda a: ok(do_action({"type":"use","ticks":1})) if not (a.get("x") is not None) else ok(do_action({"type":"look","x":a["x"],"y":a["y"],"z":a["z"]})) )
add_tool("transfer_item","Transfer/click item in currently open container menu.",props({"slot":{"type":"integer"},"button":{"type":"integer"},"mode":{"type":"string"}},["slot"]), lambda a: ok(do_action({"type":"inventory_click","slot":int(a["slot"]),"button":int(a.get("button",0)),"mode":a.get("mode","pickup")})))

add_tool("select_hotbar","Select hotbar slot (0-8).",props({"slot":{"type":"integer"}},["slot"]), lambda a: ok(do_action({"type":"hotbar","slot":int(a["slot"])})))

# --- High level / task / diagnostics ---
add_tool("find_blocks","Find blocks by id/name near player.",props({"query":{"type":"string"},"radius":{"type":"integer"},"max":{"type":"integer"}},["query"]), lambda a: ok(do_action({"type":"find_blocks","query":a["query"],"radius":int(a.get("radius",24)),"max":int(a.get("max",20))})))
add_tool("find_entities","Find entities by type/name near player.",props({"type":{"type":"string"},"name":{"type":"string"},"max":{"type":"integer"}}), lambda a: ok(do_action({"type":"find_entities","type":a.get("type",""),"name":a.get("name",""),"max":int(a.get("max",20))})))
add_tool("craft_item","Craft item using available recipes (best-effort).",props({"item":{"type":"string"},"count":{"type":"integer"}},["item"]), lambda a: ok(do_action({"type":"craft","item":a["item"],"count":int(a.get("count",1))})))
add_tool("send_chat","Send a chat message/command as the player.",props({"text":{"type":"string"}},["text"]), lambda a: ok(do_action({"type":"say","text":a["text"]})))
add_tool("run_command","Run a server command as the player (starts with /).",props({"command":{"type":"string"}},["command"]), lambda a: ok(do_action({"type":"say","text":a["command"] if str(a["command"]).startswith('/') else '/' + str(a["command"])})))

add_tool("start_task","Start autonomous high-level task in the NexusBuddy in-game agent.",props({"task":{"type":"string"}},["task"]), lambda a: ok(http_json("POST","/task",{"task":a["task"]},timeout=10)))
add_tool("get_task_status","Get current autonomous task status.",no_props(), lambda a: ok(http_json("GET","/agent/status",timeout=10)))
add_tool("cancel_task","Cancel current autonomous task / stop movement.",no_props(), lambda a: ok(http_json("POST","/agent/stop",{},timeout=10)))

add_tool("nexus_diagnose","Check bridge connection and return config/status.",no_props(), lambda a: ok({"bridge": http_json("GET","/health",timeout=5), "config": http_json("GET","/config",timeout=5), "agent": http_json("GET","/agent/status",timeout=5)}))

TOOL_MAP = {t["name"]: t for t in TOOLS}

def send(msg):
    sys.stdout.write(json.dumps(msg, ensure_ascii=False) + "\n")
    sys.stdout.flush()

def handle(req):
    method = req.get("method")
    id_ = req.get("id")
    params = req.get("params") or {}
    if method == "initialize":
        return {"jsonrpc":"2.0","id":id_,"result":{
            "protocolVersion":"2024-11-05",
            "capabilities":{"tools":{}},
            "serverInfo":{"name":"nexus-buddy-mcp","version":"0.2.0"}
        }}
    if method == "notifications/initialized":
        return None
    if method == "ping":
        return {"jsonrpc":"2.0","id":id_,"result":{}}
    if method == "tools/list":
        return {"jsonrpc":"2.0","id":id_,"result":{"tools":[{"name":t["name"],"description":t["description"],"inputSchema":t["inputSchema"]} for t in TOOLS]}}
    if method == "tools/call":
        name = params.get("name")
        args = params.get("arguments") or {}
        tool = TOOL_MAP.get(name)
        if not tool:
            return {"jsonrpc":"2.0","id":id_,"result":tool_result({"error":f"Unknown tool: {name}"}, True)}
        try:
            return {"jsonrpc":"2.0","id":id_,"result": tool["handler"](args)}
        except Exception as e:
            return {"jsonrpc":"2.0","id":id_,"result": tool_result({"error":f"{type(e).__name__}: {e}","trace":traceback.format_exc(limit=5)}, True)}
    if method == "resources/list":
        return {"jsonrpc":"2.0","id":id_,"result":{"resources":[]}}
    if method == "prompts/list":
        return {"jsonrpc":"2.0","id":id_,"result":{"prompts":[]}}
    if id_ is not None:
        return {"jsonrpc":"2.0","id":id_,"error":{"code":-32601,"message":f"Method not found: {method}"}}
    return None

def main():
    for line in sys.stdin:
        line=line.strip()
        if not line: continue
        try:
            req = json.loads(line)
        except Exception:
            continue
        resp = handle(req)
        if resp is not None:
            send(resp)

if __name__ == "__main__":
    main()

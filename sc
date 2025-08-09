-- Brainrot Auto Sniper - Ultimate Full Pack
-- Features:
--  • Accurate detection (case-insensitive exact name)
--  • Matteo removed
--  • Rich Discord webhook with JobId code block and TeleportToPlaceInstance command formatting
--  • Smart hopper (prefer servers with most free slots, avoid re-entering scanned servers)
--  • Auto-Hop toggle + Stop Auto-Hop button + 2s cooldown after teleport
--  • AutoExec/Resume (persistence via writefile/readfile or getgenv)
--  • Modern draggable GUI with Main & History tabs, Copy JobId, Join, Clear History, Export, Webhook Test
--  • History persistence & export
--  • Robust error handling & status logs

-- =========================
-- ========== CONFIG =======
-- =========================
local WEBHOOK_URL = "https://discord.com/api/webhooks/1398026344956432384/82D7Tu6818eKpFzKuy3yEM3ZlrV_G1Xw4195ESMtNb39wcCVdjEW-v0R-Hn0mo247-yI" -- <<--- Put your Discord webhook URL here
local SCAN_INTERVAL = 2.5      -- seconds between scans while running
local HOP_ATTEMPTS = 6         -- attempts to fetch server pages
local SERVER_PAGE_LIMIT = 100  -- servers per API page
local HISTORY_FILE = "brainrot_history.json"
local SETTINGS_FILE = "brainrot_settings.json"
local COOLDOWN_AFTER_TELEPORT = 2 -- seconds cooldown after teleport before scanning
local MAX_HISTORY = 300
-- =========================

-- Executor HTTP & utils check
local request = request or http_request or (syn and syn.request) or (fluxus and fluxus.request)
if not request then
    warn("Executor does not support HTTP requests. Script cannot run.")
    return
end

local HttpService = game:GetService("HttpService")
local TeleportService = game:GetService("TeleportService")
local Players = game:GetService("Players")
local LocalPlayer = Players.LocalPlayer
local CoreGui = game:GetService("CoreGui")
local UserInputService = game:GetService("UserInputService")
local RunService = game:GetService("RunService")

local PlaceId, JobId = game.PlaceId, game.JobId

-- brainrot list (Matteo removed)
local rareBrainrots = {
    "Los Combinasionas", "Dragon Cannelloni", "Agarrini la Palini", "Chicleteira Bicicleteira",
    "Las Vaquitas Saturnitas", "Pot Hotspot", "Tortuginni Dragonfruitini", "Garama and Madundung",
    "Nuclearo Dinossauro", "La Grande Combinasion", "Graipuss Medussi", "Las Tralaleritas",
    "Los Tralaleritos", "Chimpanzini Spiderini", "La Vacca Staturno Saturnita",
    "Trippi Troppi Troppa Trippa", "Piccione Macchina", "Los Crocodillitos", "Orcalero Orcala",
    "Trenostruzzo Turbo 3000", "Ballerino Lololo", "Statutino Libertino", "Gattatino Nyanino"
}

local brainrotImages = {
    "https://cdn.discordapp.com/attachments/1143621343947999293/1246651183977044008/brainrot1.png",
    "https://cdn.discordapp.com/attachments/1143621343947999293/1246651184565067867/brainrot2.png",
    "https://cdn.discordapp.com/attachments/1143621343947999293/1246651184929949706/brainrot3.png"
}

-- runtime state
local running = false                  -- general scanner running flag
local autoHopEnabled = false           -- if true, auto hop will continue across servers (persistable)
local hopCount = 0
local scannedServers = {}              -- [jobId] = true (scanned)
local history = {}                     -- { {name, jobId, time, placeId}, ... }
local lastFound = nil
local lastFoundTime = 0
local lastTeleportTime = 0

-- persistence helpers
local function canFile()
    return type(writefile) == "function" and type(readfile) == "function" and type(isfile) == "function"
end

local function saveHistory()
    if canFile() then
        pcall(function()
            writefile(HISTORY_FILE, HttpService:JSONEncode(history))
        end)
    else
        getgenv().brainrot_history = history
    end
end

local function loadHistory()
    if canFile() then
        if isfile(HISTORY_FILE) then
            local ok, content = pcall(function() return readfile(HISTORY_FILE) end)
            if ok and content then
                local ok2, t = pcall(function() return HttpService:JSONDecode(content) end)
                if ok2 and type(t) == "table" then history = t end
            end
        end
    else
        if type(getgenv().brainrot_history) == "table" then history = getgenv().brainrot_history end
    end
end

local function saveSettings()
    local settings = { autoHop = autoHopEnabled }
    if canFile() then
        pcall(function() writefile(SETTINGS_FILE, HttpService:JSONEncode(settings)) end)
    else
        getgenv().brainrot_settings = settings
    end
end

local function loadSettings()
    if canFile() then
        if isfile(SETTINGS_FILE) then
            local ok, c = pcall(function() return readfile(SETTINGS_FILE) end)
            if ok and c then
                local ok2, s = pcall(function() return HttpService:JSONDecode(c) end)
                if ok2 and type(s) == "table" and s.autoHop ~= nil then autoHopEnabled = s.autoHop end
            end
        end
    else
        if type(getgenv().brainrot_settings) == "table" and getgenv().brainrot_settings.autoHop ~= nil then
            autoHopEnabled = getgenv().brainrot_settings.autoHop
        end
    end
end

-- load persisted data
loadHistory()
loadSettings()

-- utility wrappers
local function safeRequest(opts)
    local ok, res = pcall(function() return request(opts) end)
    if ok then return res end
    return nil
end

local function safeJsonDecode(str)
    local ok, v = pcall(function() return HttpService:JSONDecode(str) end)
    if ok then return v end
    return nil
end

local function nowUTC()
    return os.date("!%Y-%m-%d %H:%M:%SZ", os.time())
end

local function copyToClipboard(text)
    if type(setclipboard) == "function" then
        pcall(setclipboard, tostring(text))
        return true
    end
    if type(syn) == "table" then
        if type(syn.set_clipboard) == "function" then
            pcall(syn.set_clipboard, tostring(text)); return true
        elseif type(syn.set_clipboard) ~= "function" and type(syn.set_clipboard) ~= "nil" and type(syn.clipboard) == "string" then
            -- older variants (fallback)
        end
    end
    -- fallback failure
    return false
end

-- Build teleport command string exactly as requested
local function teleportCommandFor(job)
    return string.format("game:GetService('TeleportService'):TeleportToPlaceInstance(%d, '%s')", PlaceId, tostring(job))
end

-- Rich webhook sender (with JobId code block and TeleportToPlaceInstance command)
local function sendWebhookRich(name, jobId, playersInfo)
    if not WEBHOOK_URL or WEBHOOK_URL == "" then return false, "No webhook URL set" end

    local jobStr = tostring(jobId or JobId)
    local ts = nowUTC()
    -- fetch game info best-effort
    local gameName = ("Place %d"):format(PlaceId)
    local gameThumb = nil
    do
        local res = safeRequest({ Url = ("https://games.roblox.com/v1/games/%d"):format(PlaceId), Method = "GET" })
        if res and res.Body then
            local info = safeJsonDecode(res.Body)
            if type(info) == "table" and info.name then gameName = info.name end
            if type(info) == "table" and info.universeId then
                gameThumb = ("https://tr.rbxcdn.com/%d/150x150/false/format/png"):format(info.universeId)
            end
        end
    end

    local embed = {
        username = "🧠 Brainrot Scanner",
        avatar_url = "https://cdn-icons-png.flaticon.com/512/616/616408.png",
        embeds = {{
            title = "🚨 RARE BRAINROT DETECTED!",
            description = ("**%s** bulundu — otomatik bildirim."):format(tostring(name)),
            color = tonumber(0x1ABC9C),
            fields = {
                { name = "🧠 Brainrot", value = "```" .. tostring(name) .. "```", inline = true },
                { name = "🆔 JobId", value = "```" .. jobStr .. "```", inline = true },
                { name = "⏱ Found at (UTC)", value = ts, inline = true },
                { name = "🔗 Join Link", value = ("[Click to Join](https://www.roblox.com/games/%d/%s)"):format(PlaceId, jobStr), inline = false },
                { name = "💻 Teleport Command", value = "```" .. teleportCommandFor(jobStr) .. "```", inline = false },
            },
            footer = { text = "Steal a Brainrot • Auto Sniper" },
            timestamp = os.date("!%Y-%m-%dT%H:%M:%SZ", os.time())
        }}
    }

    if playersInfo then
        table.insert(embed.embeds[1].fields, { name = "👥 Players", value = tostring(playersInfo), inline = true })
    end
    if gameThumb then
        embed.embeds[1].thumbnail = { url = gameThumb }
    else
        embed.embeds[1].image = { url = brainrotImages[math.random(1, #brainrotImages)] }
    end

    local payload = HttpService:JSONEncode(embed)
    local ok, res = pcall(function()
        return request({
            Url = WEBHOOK_URL,
            Method = "POST",
            Headers = { ["Content-Type"] = "application/json" },
            Body = payload
        })
    end)
    if not ok or not res then return false, "Request failed" end
    -- Some executors return status, some don't. Assume success if no error.
    if type(res) == "table" and (res.StatusCode == 204 or res.StatusCode == 200 or res.StatusCode == 201) then
        return true
    end
    return true
end

-- Accurate detection: case-insensitive exact matching (full name only)
local function equalsCI(a, b)
    if not a or not b then return false end
    return string.lower(tostring(a)) == string.lower(tostring(b))
end

local function checkForBrainrots()
    -- return name, modelRef
    for _, obj in ipairs(workspace:GetDescendants()) do
        if obj:IsA("Model") then
            for _, name in ipairs(rareBrainrots) do
                if equalsCI(obj.Name, name) and obj:IsDescendantOf(workspace) then
                    return obj.Name, obj
                end
            end
        else
            if (obj:IsA("BasePart") or obj:IsA("MeshPart") or obj:IsA("UnionOperation")) and obj.Parent and obj.Parent:IsA("Model") then
                for _, name in ipairs(rareBrainrots) do
                    if equalsCI(obj.Parent.Name, name) and obj.Parent:IsDescendantOf(workspace) then
                        return obj.Parent.Name, obj.Parent
                    end
                end
            end
        end
    end
    return nil, nil
end

-- Server picker: prefer servers with most free slots, avoid scannedServers and current JobId
local function pickBestServerFromList(data)
    local candidates = {}
    for _, s in ipairs(data) do
        if s.id and tostring(s.id) ~= tostring(JobId) and not scannedServers[tostring(s.id)] and type(s.playing) == "number" and type(s.maxPlayers) == "number" and s.playing < s.maxPlayers then
            table.insert(candidates, s)
        end
    end
    if #candidates == 0 then return nil end
    table.sort(candidates, function(a,b)
        local freeA = a.maxPlayers - a.playing
        local freeB = b.maxPlayers - b.playing
        if freeA ~= freeB then return freeA > freeB end -- more free slots first
        if a.playing ~= b.playing then return a.playing < b.playing end
        return tostring(a.id) < tostring(b.id)
    end)
    return candidates[1]
end

local function serverHop()
    for attempt = 1, HOP_ATTEMPTS do
        local url = ("https://games.roblox.com/v1/games/%d/servers/Public?sortOrder=Asc&limit=%d"):format(PlaceId, SERVER_PAGE_LIMIT)
        local res = safeRequest({ Url = url, Method = "GET" })
        if res and res.Body then
            local parsed = safeJsonDecode(res.Body)
            if parsed and parsed.data and type(parsed.data) == "table" then
                local pick = pickBestServerFromList(parsed.data)
                if pick then
                    -- mark it so we don't try again if teleport fails
                    scannedServers[tostring(pick.id)] = false
                    local ok, err = pcall(function()
                        TeleportService:TeleportToPlaceInstance(PlaceId, pick.id, LocalPlayer)
                    end)
                    if ok then
                        hopCount = hopCount + 1
                        lastTeleportTime = os.time()
                        return true
                    else
                        -- mark as scanned to avoid retrying
                        scannedServers[tostring(pick.id)] = true
                    end
                end
            end
        end
        task.wait(1 + attempt * 0.2)
    end
    return false
end

-- GUI creation (modern)
local UI = {}
local function createUI()
    -- remove old
    for _,c in ipairs(CoreGui:GetChildren()) do
        if c.Name == "BrainrotUltimateUI" then c:Destroy() end
    end

    local gui = Instance.new("ScreenGui")
    gui.Name = "BrainrotUltimateUI"
    gui.ResetOnSpawn = false
    gui.Parent = CoreGui

    local frame = Instance.new("Frame", gui)
    frame.Size = UDim2.new(0, 520, 0, 300)
    frame.Position = UDim2.new(0, 30, 0, 90)
    frame.BackgroundColor3 = Color3.fromRGB(20, 22, 26)
    frame.BorderSizePixel = 0
    frame.Active = true
    frame.Draggable = true
    Instance.new("UICorner", frame).CornerRadius = UDim.new(0, 10)

    -- header
    local header = Instance.new("Frame", frame)
    header.Size = UDim2.new(1, 0, 0, 40)
    header.Position = UDim2.new(0, 0, 0, 0)
    header.BackgroundTransparency = 1

    local title = Instance.new("TextLabel", header)
    title.Text = "🧠 Brainrot Auto Sniper — Ultimate"
    title.TextColor3 = Color3.fromRGB(235,235,235)
    title.Font = Enum.Font.GothamBold
    title.TextSize = 16
    title.BackgroundTransparency = 1
    title.Position = UDim2.new(0, 12, 0, 10)
    title.Size = UDim2.new(0.7, 0, 0, 20)

    local closeBtn = Instance.new("TextButton", header)
    closeBtn.Text = "×"
    closeBtn.Size = UDim2.new(0, 28, 0, 28)
    closeBtn.Position = UDim2.new(1, -38, 0, 6)
    closeBtn.Font = Enum.Font.GothamBold
    closeBtn.TextSize = 18
    closeBtn.BackgroundTransparency = 0.7
    closeBtn.TextColor3 = Color3.fromRGB(200,200,200)
    Instance.new("UICorner", closeBtn).CornerRadius = UDim.new(0, 6)

    -- tabs
    local tabs = Instance.new("Frame", frame)
    tabs.Size = UDim2.new(1, -24, 0, 34)
    tabs.Position = UDim2.new(0, 12, 0, 46)
    tabs.BackgroundTransparency = 1

    local tabMain = Instance.new("TextButton", tabs)
    tabMain.Text = "Scanner"
    tabMain.Size = UDim2.new(0, 120, 1, 0)
    tabMain.Position = UDim2.new(0, 0, 0, 0)
    tabMain.Font = Enum.Font.Gotham
    tabMain.TextSize = 14
    tabMain.BackgroundColor3 = Color3.fromRGB(60, 60, 68)
    tabMain.TextColor3 = Color3.fromRGB(230,230,230)
    Instance.new("UICorner", tabMain).CornerRadius = UDim.new(0,6)

    local tabHistory = Instance.new("TextButton", tabs)
    tabHistory.Text = "History"
    tabHistory.Size = UDim2.new(0, 120, 1, 0)
    tabHistory.Position = UDim2.new(0, 132, 0, 0)
    tabHistory.Font = Enum.Font.Gotham
    tabHistory.TextSize = 14
    tabHistory.BackgroundColor3 = Color3.fromRGB(38, 40, 46)
    tabHistory.TextColor3 = Color3.fromRGB(200,200,200)
    Instance.new("UICorner", tabHistory).CornerRadius = UDim.new(0,6)

    -- content panels
    local panelMain = Instance.new("Frame", frame)
    panelMain.Position = UDim2.new(0, 12, 0, 86)
    panelMain.Size = UDim2.new(1, -24, 0, 200)
    panelMain.BackgroundTransparency = 1

    local panelHistory = Instance.new("Frame", frame)
    panelHistory.Position = panelMain.Position
    panelHistory.Size = panelMain.Size
    panelHistory.BackgroundTransparency = 1
    panelHistory.Visible = false

    -- main content widgets
    local status = Instance.new("TextLabel", panelMain)
    status.Position = UDim2.new(0, 0, 0, 0)
    status.Size = UDim2.new(1, 0, 0, 20)
    status.BackgroundTransparency = 1
    status.Text = "Status: Idle"
    status.Font = Enum.Font.Gotham
    status.TextSize = 14
    status.TextColor3 = Color3.fromRGB(210,210,210)

    local hopLbl = Instance.new("TextLabel", panelMain)
    hopLbl.Position = UDim2.new(0, 0, 0, 26)
    hopLbl.Size = UDim2.new(0.5, -6, 0, 20)
    hopLbl.BackgroundTransparency = 1
    hopLbl.Text = "Hop Count: 0"
    hopLbl.Font = Enum.Font.Gotham
    hopLbl.TextSize = 13
    hopLbl.TextColor3 = Color3.fromRGB(200,200,200)

    local foundLbl = Instance.new("TextLabel", panelMain)
    foundLbl.Position = UDim2.new(0.5, 6, 0, 26)
    foundLbl.Size = UDim2.new(0.5, -6, 0, 20)
    foundLbl.BackgroundTransparency = 1
    foundLbl.Text = "Last Found: None"
    foundLbl.Font = Enum.Font.Gotham
    foundLbl.TextSize = 13
    foundLbl.TextColor3 = Color3.fromRGB(200,200,200)

    local startAutoBtn = Instance.new("TextButton", panelMain)
    startAutoBtn.Position = UDim2.new(0, 0, 0, 56)
    startAutoBtn.Size = UDim2.new(0, 140, 0, 36)
    startAutoBtn.Text = "Start Auto-Hop"
    startAutoBtn.Font = Enum.Font.GothamBold
    startAutoBtn.TextSize = 14
    startAutoBtn.TextColor3 = Color3.fromRGB(255,255,255)
    startAutoBtn.BackgroundColor3 = Color3.fromRGB(50,150,70)
    Instance.new("UICorner", startAutoBtn).CornerRadius = UDim.new(0,8)

    local stopAutoBtn = Instance.new("TextButton", panelMain)
    stopAutoBtn.Position = UDim2.new(0, 156, 0, 56)
    stopAutoBtn.Size = UDim2.new(0, 120, 0, 36)
    stopAutoBtn.Text = "Stop Auto-Hop"
    stopAutoBtn.Font = Enum.Font.GothamBold
    stopAutoBtn.TextSize = 14
    stopAutoBtn.TextColor3 = Color3.fromRGB(255,255,255)
    stopAutoBtn.BackgroundColor3 = Color3.fromRGB(160,60,60)
    Instance.new("UICorner", stopAutoBtn).CornerRadius = UDim.new(0,8)

    local autostartToggle = Instance.new("TextButton", panelMain)
    autostartToggle.Position = UDim2.new(0, 292, 0, 56)
    autostartToggle.Size = UDim2.new(0, 120, 0, 36)
    autostartToggle.Text = "AutoExec: Off"
    autostartToggle.Font = Enum.Font.GothamBold
    autostartToggle.TextSize = 13
    autostartToggle.TextColor3 = Color3.fromRGB(255,255,255)
    autostartToggle.BackgroundColor3 = Color3.fromRGB(80,80,90)
    Instance.new("UICorner", autostartToggle).CornerRadius = UDim.new(0,8)

    local webhookTestBtn = Instance.new("TextButton", panelMain)
    webhookTestBtn.Position = UDim2.new(0, 0, 0, 104)
    webhookTestBtn.Size = UDim2.new(0, 140, 0, 32)
    webhookTestBtn.Text = "Webhook Test"
    webhookTestBtn.Font = Enum.Font.Gotham
    webhookTestBtn.TextSize = 13
    webhookTestBtn.TextColor3 = Color3.fromRGB(255,255,255)
    webhookTestBtn.BackgroundColor3 = Color3.fromRGB(70,70,140)
    Instance.new("UICorner", webhookTestBtn).CornerRadius = UDim.new(0,8)

    local clearHistoryBtn = Instance.new("TextButton", panelMain)
    clearHistoryBtn.Position = UDim2.new(0, 156, 0, 104)
    clearHistoryBtn.Size = UDim2.new(0, 120, 0, 32)
    clearHistoryBtn.Text = "Clear History"
    clearHistoryBtn.Font = Enum.Font.Gotham
    clearHistoryBtn.TextSize = 13
    clearHistoryBtn.TextColor3 = Color3.fromRGB(255,255,255)
    clearHistoryBtn.BackgroundColor3 = Color3.fromRGB(90,60,60)
    Instance.new("UICorner", clearHistoryBtn).CornerRadius = UDim.new(0,8)

    local exportBtn = Instance.new("TextButton", panelMain)
    exportBtn.Position = UDim2.new(0, 292, 0, 104)
    exportBtn.Size = UDim2.new(0, 120, 0, 32)
    exportBtn.Text = "Export History"
    exportBtn.Font = Enum.Font.Gotham
    exportBtn.TextSize = 13
    exportBtn.TextColor3 = Color3.fromRGB(255,255,255)
    exportBtn.BackgroundColor3 = Color3.fromRGB(80,80,90)
    Instance.new("UICorner", exportBtn).CornerRadius = UDim.new(0,8)

    -- history scroll
    local histScroll = Instance.new("ScrollingFrame", panelHistory)
    histScroll.Size = UDim2.new(1, 0, 1, 0)
    histScroll.Position = UDim2.new(0, 0, 0, 0)
    histScroll.BackgroundTransparency = 1
    histScroll.ScrollBarThickness = 6
    local uiList = Instance.new("UIListLayout", histScroll)
    uiList.Padding = UDim.new(0, 8)
    uiList.SortOrder = Enum.SortOrder.LayoutOrder

    -- helpers to update UI
    local function setStatus(t)
        status.Text = "Status: " .. tostring(t)
    end
    local function updateHop()
        hopLbl.Text = "Hop Count: " .. tostring(hopCount)
    end
    local function updateFound()
        foundLbl.Text = "Last Found: " .. tostring(lastFound or "None")
    end

    local function renderHistory()
        for _, child in ipairs(histScroll:GetChildren()) do
            if child:IsA("Frame") then child:Destroy() end
        end
        for i = 1, #history do
            local rec = history[i]
            local entry = Instance.new("Frame", histScroll)
            entry.Size = UDim2.new(1, -12, 0, 68)
            entry.BackgroundColor3 = Color3.fromRGB(32, 34, 38)
            entry.BorderSizePixel = 0
            Instance.new("UICorner", entry).CornerRadius = UDim.new(0, 8)

            local label = Instance.new("TextLabel", entry)
            label.BackgroundTransparency = 1
            label.Position = UDim2.new(0, 8, 0, 6)
            label.Size = UDim2.new(1, -140, 0, 56)
            label.Font = Enum.Font.Gotham
            label.TextSize = 13
            label.TextColor3 = Color3.fromRGB(230,230,230)
            label.Text = string.format("%s\nJobId: %s\n%s", tostring(rec.name), tostring(rec.jobId), tostring(rec.time))
            label.TextXAlignment = Enum.TextXAlignment.Left
            label.TextYAlignment = Enum.TextYAlignment.Top

            local copyBtn = Instance.new("TextButton", entry)
            copyBtn.Size = UDim2.new(0, 58, 0, 26)
            copyBtn.Position = UDim2.new(1, -64, 0, 8)
            copyBtn.Text = "Copy"
            copyBtn.Font = Enum.Font.Gotham
            copyBtn.TextSize = 13
            copyBtn.TextColor3 = Color3.fromRGB(255,255,255)
            copyBtn.BackgroundColor3 = Color3.fromRGB(86,86,92)
            Instance.new("UICorner", copyBtn).CornerRadius = UDim.new(0,6)

            local joinBtn = Instance.new("TextButton", entry)
            joinBtn.Size = UDim2.new(0, 58, 0, 26)
            joinBtn.Position = UDim2.new(1, -64, 0, 36)
            joinBtn.Text = "Join"
            joinBtn.Font = Enum.Font.Gotham
            joinBtn.TextSize = 13
            joinBtn.TextColor3 = Color3.fromRGB(255,255,255)
            joinBtn.BackgroundColor3 = Color3.fromRGB(60,130,210)
            Instance.new("UICorner", joinBtn).CornerRadius = UDim.new(0,6)

            copyBtn.MouseButton1Click:Connect(function()
                local ok = copyToClipboard(tostring(rec.jobId))
                if ok then setStatus("JobId copied to clipboard.") else setStatus("Copy failed (no clipboard support).") end
            end)
            joinBtn.MouseButton1Click:Connect(function()
                pcall(function() TeleportService:TeleportToPlaceInstance(PlaceId, rec.jobId, LocalPlayer) end)
            end)
        end
        task.delay(0.05, function()
            histScroll.CanvasSize = UDim2.new(0,0,0, uiList.AbsoluteContentSize.Y + 12)
        end)
    end

    -- button behaviors
    tabMain.MouseButton1Click:Connect(function()
        panelMain.Visible = true
        panelHistory.Visible = false
        tabMain.BackgroundColor3 = Color3.fromRGB(60,60,68)
        tabHistory.BackgroundColor3 = Color3.fromRGB(38,40,46)
    end)
    tabHistory.MouseButton1Click:Connect(function()
        panelMain.Visible = false
        panelHistory.Visible = true
        tabMain.BackgroundColor3 = Color3.fromRGB(38,40,46)
        tabHistory.BackgroundColor3 = Color3.fromRGB(60,60,68)
        renderHistory()
    end)

    closeBtn.MouseButton1Click:Connect(function() gui:Destroy() end)

    startAutoBtn.MouseButton1Click:Connect(function()
        autoHopEnabled = true
        running = true
        saveSettings()
        setStatus("Auto-Hop started")
    end)
    stopAutoBtn.MouseButton1Click:Connect(function()
        autoHopEnabled = false
        running = false
        saveSettings()
        setStatus("Auto-Hop stopped")
    end)

    autostartToggle.MouseButton1Click:Connect(function()
        autoHopEnabled = not autoHopEnabled
        autostartToggle.Text = autoHopEnabled and "AutoExec: On" or "AutoExec: Off"
        saveSettings()
        setStatus("AutoExec set to " .. tostring(autoHopEnabled))
    end)
    -- initial autostart label
    autostartToggle.Text = autoHopEnabled and "AutoExec: On" or "AutoExec: Off"

    webhookTestBtn.MouseButton1Click:Connect(function()
        setStatus("Sending webhook test...")
        local ok, err = sendWebhookRich("TEST_BRAINROT", JobId, ("Players: %d"):format(#Players:GetPlayers()))
        if ok then setStatus("Webhook test sent.") else setStatus("Webhook test failed: "..tostring(err)) end
    end)

    clearHistoryBtn.MouseButton1Click:Connect(function()
        history = {}
        saveHistory()
        renderHistory()
        setStatus("History cleared.")
    end)

    exportBtn.MouseButton1Click:Connect(function()
        local payload = HttpService:JSONEncode(history)
        local ok = copyToClipboard(payload)
        if ok then setStatus("History JSON copied to clipboard.") else
            if canFile() then
                pcall(function() writefile("brainrot_history_export.json", payload) end)
                setStatus("History exported to brainrot_history_export.json")
            else
                setStatus("Export failed: no clipboard/writefile.")
            end
        end
    end)

    -- return UI handles
    return {
        setStatus = setStatus,
        updateHop = function() updateHop() end,
        updateFound = function() updateFound() end,
        addHistory = function(n, j)
            table.insert(history, 1, { name = n, jobId = tostring(j), time = nowUTC(), placeId = PlaceId })
            if #history > MAX_HISTORY then table.remove(history) end
            saveHistory()
            renderHistory()
        end,
        uiUpdate = function() updateHop(); updateFound() end
    }
end

-- create UI
local ui = createUI()
ui.setStatus("Idle")
ui.uiUpdate()

-- main loop
task.spawn(function()
    -- ensure current server marked as not scanned at start
    if scannedServers[tostring(JobId)] == nil then scannedServers[tostring(JobId)] = false end

    -- if autoHopEnabled persisted and set, start running immediately (autoexec-like behavior)
    if autoHopEnabled then
        running = true
        ui.setStatus("Auto-Hop resumed (from settings).")
    end

    while true do
        task.wait(SCAN_INTERVAL)
        -- cooldown: if just teleported, wait COOLDOWN_AFTER_TELEPORT seconds
        if os.time() - lastTeleportTime < COOLDOWN_AFTER_TELEPORT then
            ui.setStatus("Cooling down after teleport...")
            continue
        end

        if not running then
            ui.setStatus("Idle")
            continue
        end

        -- detect
        local name, modelRef = checkForBrainrots()
        if name and modelRef then
            if lastFound ~= name or (os.time() - lastFoundTime) > 10 then
                -- send webhook (best-effort players info)
                local playersInfo = ("Players: %d"):format(#Players:GetPlayers())
                local ok, err = sendWebhookRich(name, JobId, playersInfo)
                if ok then
                    ui.addHistory(name, JobId)
                    ui.setStatus(("Detected %s — webhook sent."):format(name))
                else
                    ui.setStatus(("Detected %s — webhook failed: %s"):format(name, tostring(err)))
                end
                scannedServers[tostring(JobId)] = true
                lastFound = name
                lastFoundTime = os.time()
            end
            ui.uiUpdate()
            task.wait(2) -- small delay after find
        else
            -- nothing found; mark current server scanned and hop if autoHopEnabled
            if scannedServers[tostring(JobId)] == false then scannedServers[tostring(JobId)] = true end
            ui.setStatus("Not found — attempting hop.")
            ui.uiUpdate()
            -- if autoHopEnabled/ running is true, hop
            if autoHopEnabled then
                local hopped = serverHop()
                if hopped then
                    ui.setStatus("Teleporting to next server...")
                    -- after teleport occurs, script may stop. ensure we note the time
                    lastTeleportTime = os.time()
                    task.wait(COOLDOWN_AFTER_TELEPORT)
                else
                    ui.setStatus("No suitable server found — retrying soon.")
                    task.wait(6)
                end
            else
                ui.setStatus("Auto-Hop disabled. Stopped hopping.")
                running = false
            end
        end
        ui.uiUpdate()
    end
end)

-- Keybind: K to toggle UI visibility
UserInputService.InputBegan:Connect(function(input, processed)
    if processed then return end
    if input.KeyCode == Enum.KeyCode.K then
        local g = CoreGui:FindFirstChild("BrainrotUltimateUI")
        if g then g.Enabled = not g.Enabled end
    end
end)

-- Final note
print("Brainrot Auto Sniper loaded. Open the UI (if hidden) or press K. Set WEBHOOK_URL at the top.")

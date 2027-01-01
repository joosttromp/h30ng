-- H30NG test script: shows the link values and the keys you press. Read only: it never sends anything to the module.
-- Keys: up/down move the bar, OK counts, hold OK resets, Back exits.
local pos, count, last, runs = 5, 0, "none", 0

local KEYS = {
  [EVT_VIRTUAL_PREV] = "Up", [EVT_VIRTUAL_NEXT] = "Down", [EVT_VIRTUAL_ENTER] = "OK",
  [EVT_VIRTUAL_ENTER_LONG] = "OK (held)",
}

local function row(y, name, value)
  lcd.drawText(20, y, name)
  lcd.drawText(260, y, value, BOLD)
end

local function run(event)
  if event == EVT_VIRTUAL_EXIT then return 2 end
  runs = runs + 1
  if KEYS[event] then last = KEYS[event] end
  if event == EVT_VIRTUAL_PREV then pos = math.min(10, pos + 1) end
  if event == EVT_VIRTUAL_NEXT then pos = math.max(0, pos - 1) end
  if event == EVT_VIRTUAL_ENTER then count = count + 1 end
  if event == EVT_VIRTUAL_ENTER_LONG then count, pos = 0, 5 end

  lcd.clear()
  lcd.drawFilledRectangle(0, 0, LCD_W, 40, COLOR_THEME_SECONDARY1)
  lcd.drawText(20, 5, "H30NG test script", MIDSIZE + COLOR_THEME_PRIMARY2)

  local up = getRSSI() ~= 0
  row(60, "Module link", up and "receiver connected" or "no receiver")
  row(90, "Uplink quality", getValue("RQly") .. " %")
  row(120, "Uplink signal", getValue("1RSS") .. " dBm")
  row(150, "Downlink quality", getValue("TQly") .. " %")
  row(180, "Downlink signal", getValue("TRSS") .. " dBm")

  row(240, "Last key", last)
  row(270, "OK pressed", count .. " times")
  row(300, "Bar", pos .. " of 10")
  lcd.drawGauge(20, 335, 400, 24, pos, 10, COLOR_THEME_FOCUS)

  lcd.drawText(20, 400, "Up/Down move the bar. OK counts, hold OK to reset. Back exits.", COLOR_THEME_DISABLED)
  lcd.drawText(LCD_W - 20, 440, "cycle " .. runs, RIGHT + SMLSIZE + COLOR_THEME_DISABLED)
  return 0
end

return { run = run }

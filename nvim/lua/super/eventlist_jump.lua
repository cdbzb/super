-- Jump from an EventList reference to the block where that list is defined.
--
-- Name under cursor, in order of preference:
--   1. a symbol: \verse  'verse'   (e.g. eventList: \verse, EventList(\verse))
--   2. cursor anywhere on `EventList(\verse ...)` / `asEventList(\verse ...)`
--   3. a variable bound earlier in the buffer: `e = EventList(\verse ...)`
--      or `EventList(\verse).clear.use { |e|`
--
-- "Definition" = a line that builds the list, ranked:
--   3  EventList(\n ...).clear...   /  .asEventList(\n ...)
--      EventList.sequenced(\n, ...)  (class-built lists, e.g. Mandarin.sc)
--   2  EventList(\n, type)          (second arg sets defaultType)
-- Plain references (EventList(\n).play) only show if no definition exists.
-- A definition inside the cursor's own src block wins outright; otherwise
-- several candidates go to vim.ui.select. Commented lines are ignored.
--
-- This is the last fallback of super/origin.lua's open_name, after #+NAME:
-- blocks and :SC_DEFINES: drawers, which cover org. So on disk it only searches
-- .sc/.scd under ~/tank/super (class-built lists: Mandarin, Yoeminrak); loaded
-- buffers, org included, are still searched in memory (cheap, and unsaved).
local M = {}

M.roots = {
  vim.fn.expand('~/tank/super'),
}
M.globs = {
  '*.scd', '*.sc',
  '!*archive*', '!*tangled*.scd', '!standalone-tests/**',
  '!original zettelkasten files/**',
}

local function esc(s) return (s:gsub('%W', '%%%0')) end

-- ---------------------------------------------------------------- name lookup

local function symbol_at(line, col) -- col 1-indexed
  -- \name
  for s, name, e in line:gmatch('()\\([%a_][%w_]*)()') do
    if col >= s and col < e then return name end
  end
  -- 'name'
  for s, name, e in line:gmatch("()'([%a_][%w_]*)'()") do
    if col >= s and col < e then return name end
  end
end

local function call_at(line, col)
  for s, name, e in line:gmatch('()EventList%s*%(%s*[\\\']([%a_][%w_]*)\'?()') do
    if col >= s and col <= e then return name end
  end
end

local function var_binding(var, cur)
  local v = esc(var)
  for l = cur, math.max(1, cur - 500), -1 do
    local t = vim.fn.getline(l)
    local n = t:match('%f[%w_]' .. v .. '%s*=%s*EventList%s*%(%s*[\\\']([%a_][%w_]*)')
      or t:match('%f[%w_]' .. v .. '%s*=.-asEventList%s*%(%s*[\\\']([%a_][%w_]*)')
      or t:match('EventList%s*%(%s*[\\\']([%a_][%w_]*).-%.use%s*{%s*|%s*' .. v .. '%s*|')
    if n then return n end
  end
end

function M.name_under_cursor()
  local line = vim.api.nvim_get_current_line()
  local col = vim.api.nvim_win_get_cursor(0)[2] + 1
  local n = symbol_at(line, col) or call_at(line, col)
  if n then return n end
  local word = vim.fn.expand('<cword>')
  if word ~= '' and word ~= 'EventList' then
    n = var_binding(word, vim.fn.line('.'))
    if n then return n end
  end
  -- last resort: first EventList(\x) on the line
  return line:match('EventList%s*%(%s*[\\\']([%a_][%w_]*)')
end

-- ---------------------------------------------------------------- ranking

local function score(text, name)
  if text:match('^%s*//') then return nil end
  local n = esc(name)
  local open = 'EventList%s*%(%s*[\\\']' .. n .. '\'?%f[^%w_]'
  if text:find('EventList%.sequenced%s*%(%s*[\\\']' .. n .. '\'?%f[^%w_]') then
    if text:find('//.-EventList%.sequenced') then return nil end
    return 3
  end
  local s, e = text:find(open)
  if s then
    -- strip anything after a trailing // comment
    local code = text:gsub('%s//.*$', '')
    if code:sub(1, s - 1):match('//') then return nil end
    local rest = code:sub(e + 1)
    if rest:match('^[^;]-%.clear%f[^%w_]') then return 3 end
    if text:sub(1, s - 1):match('as$') then return 3 end -- asEventList(\n ...)
    if rest:match('^%s*,') then return 2 end
    return 0
  end
end

-- ---------------------------------------------------------------- search

local function open_bufs()
  local by_path = {}
  for _, b in ipairs(vim.api.nvim_list_bufs()) do
    if vim.api.nvim_buf_is_loaded(b) then
      local p = vim.api.nvim_buf_get_name(b)
      if p ~= '' then by_path[vim.fn.resolve(p)] = b end
    end
  end
  return by_path
end

local function collect(name)
  local hits, bufs = {}, open_bufs()
  local function push(path, lnum, text)
    local s = score(text, name)
    if s then
      hits[#hits + 1] = { filename = path, lnum = lnum, text = vim.trim(text), score = s }
    end
  end

  -- loaded buffers: in-memory lines
  for path, b in pairs(bufs) do
    if path:match('%.org$') or path:match('%.scd?$') or vim.bo[b].filetype == 'supercollider' then
      for i, t in ipairs(vim.api.nvim_buf_get_lines(b, 0, -1, false)) do
        if t:find(name, 1, true) and t:find('EventList', 1, true) then push(path, i, t) end
      end
    end
  end

  -- disk, skipping anything already covered by a buffer
  local cmd = { 'rg', '--no-heading', '--with-filename', '-n', '--no-messages',
    '-e', 'EventList(\\.sequenced)?\\s*\\(\\s*[\\\\\']' .. name .. '\\b' }
  for _, g in ipairs(M.globs) do vim.list_extend(cmd, { '-g', g }) end
  for _, r in ipairs(M.roots) do
    if vim.fn.isdirectory(r) == 1 then cmd[#cmd + 1] = r end
  end
  local out = vim.fn.systemlist(cmd)
  for _, l in ipairs(out) do
    local path, lnum, text = l:match('^(.-):(%d+):(.*)$')
    if path then
      path = vim.fn.resolve(path)
      if not bufs[path] then push(path, tonumber(lnum), text) end
    end
  end
  return hits
end

-- ---------------------------------------------------------------- jump

local function jump(h)
  vim.cmd("normal! m'")
  local b = vim.fn.bufnr(h.filename)
  if b ~= -1 and vim.api.nvim_buf_is_loaded(b) and b ~= vim.api.nvim_get_current_buf() then
    vim.cmd('buffer ' .. b)
  elseif b ~= vim.api.nvim_get_current_buf() then
    vim.cmd('edit ' .. vim.fn.fnameescape(h.filename))
  end
  vim.api.nvim_win_set_cursor(0, { h.lnum, 0 })
  vim.cmd('normal! zvzz^')
end

-- <localleader>ed: hand the name to super/origin.lua's open_name, which owns the
-- lookup order (drawer, then regex_definition below).
function M.goto_definition()
  local name = M.name_under_cursor()
  if not name then
    vim.notify('No EventList name under cursor', vim.log.levels.WARN)
    return
  end
  require('super.origin').open_name(name)
end

-- Regex search for the line that builds EventList \name. Jumps (or offers a
-- picker) and answers true; answers false when nothing mentions the name.
function M.regex_definition(name)
  local hits = collect(name)
  local best = -1
  for _, h in ipairs(hits) do best = math.max(best, h.score) end
  if best < 0 then return false end
  local keep = {}
  for _, h in ipairs(hits) do
    if h.score == best then keep[#keep + 1] = h end
  end

  -- current file first, nearest above cursor first; other files after
  local cur = vim.fn.resolve(vim.api.nvim_buf_get_name(0))
  local here = vim.fn.line('.')
  table.sort(keep, function(a, b)
    local ah, bh = a.filename == cur, b.filename == cur
    if ah ~= bh then return ah end
    if ah then
      local da = a.lnum <= here and here - a.lnum or 1e9 + a.lnum
      local db = b.lnum <= here and here - b.lnum or 1e9 + b.lnum
      return da < db
    end
    if a.filename ~= b.filename then return a.filename < b.filename end
    return a.lnum < b.lnum
  end)

  if best == 0 then
    vim.notify('No definition of \\' .. name .. ' found; showing references', vim.log.levels.INFO)
  end
  if #keep == 1 then jump(keep[1]) return true end
  local top = keep[1]
  if top.filename == cur and top.lnum <= here then
    local bstart = vim.fn.search([[\c^\s*#+begin_src]], 'bnW')
    local bend = vim.fn.search([[\c^\s*#+end_src]], 'bnW')
    if bstart > 0 and bstart > bend and top.lnum > bstart then jump(top) return true end
  end
  vim.ui.select(keep, {
    prompt = 'EventList \\' .. name,
    format_item = function(h)
      return string.format('%s:%d  %s', vim.fn.fnamemodify(h.filename, ':t'), h.lnum, h.text)
    end,
  }, function(h) if h then jump(h) end end)
  return true
end

-- Ask the live sclang for EventList(\name).names and show them.
function M.show_names()
  local name = M.name_under_cursor()
  if not name then
    vim.notify('No EventList name under cursor', vim.log.levels.WARN)
    return
  end
  local sclang = require('scnvim.sclang')
  if not sclang.is_running() then
    vim.notify('sclang not running', vim.log.levels.WARN)
    return
  end
  -- 'name' not \name: SCNvim.eval wraps expr in a string literal, which eats backslashes
  local expr = string.format(
    [[EventList.all['%s'].isNil.if { "<none>" } { EventList('%s').names.asArray.sort.join(" ") }]],
    name, name)
  sclang.eval(expr, function(res)
    vim.schedule(function()
      local msg = (res == '<none>') and ('EventList \\' .. name .. ' not loaded')
        or (res == '' and ('EventList \\' .. name .. ': no names'))
        or ('EventList \\' .. name .. ': ' .. res)
      vim.notify(msg, vim.log.levels.INFO)
    end)
  end)
end

function M.setup()
  vim.api.nvim_create_user_command('EventListDef', M.goto_definition,
    { desc = 'Jump to the block defining the EventList under cursor' })
  vim.api.nvim_create_autocmd('FileType', {
    pattern = { 'org', 'supercollider' },
    callback = function(ev)
      vim.keymap.set('n', '<localleader>ed', M.goto_definition,
        { buffer = ev.buf, desc = 'EventList: go to definition' })
      vim.keymap.set('n', '<localleader>en', M.show_names,
        { buffer = ev.buf, desc = 'EventList: names' })
    end,
  })
end

return M

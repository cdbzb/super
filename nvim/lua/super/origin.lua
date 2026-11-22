-- Origin: the nvim side of Trek/MW-Classes/Origin.sc.
--
-- 1. send marker: scnvim_org.send_block appends "// @origin <path>:<line>" to the
--    last sent line, so sclang knows which org block built what (M.marker).
-- 2. stamped(): sclang reports each named object a marked block built; the
--    token ("EventList:groove", "MicroKeys:harp") is added to the enclosing heading's
--    :SC_DEFINES: property, creating the drawer if needed. Edits go through the
--    buffer (org.org is usually open and unsaved) and are left unsaved.
-- 3. open_name(): the single lookup path for <localleader>ed and Origin:open.
--    Finds the drawer holding a token (loaded buffers first, rg over the refile
--    targets for the rest) and jumps into that heading's block. The drawer moves
--    with refiles, so SC's stored line and the regex search are only fallbacks.
local M = {}

M.prop = 'SC_DEFINES'

local function norm(p) return vim.fn.resolve(vim.fn.fnamemodify(p, ':p')) end

local function buf_for(path)
  path = norm(path)
  for _, b in ipairs(vim.api.nvim_list_bufs()) do
    if vim.api.nvim_buf_is_loaded(b) and norm(vim.api.nvim_buf_get_name(b)) == path then
      return b
    end
  end
end

-- ------------------------------------------------------------ send marker

function M.marker(buf, lnum)
  local path = vim.api.nvim_buf_get_name(buf or 0)
  if path == '' then return nil end
  return string.format(' // @origin %s:%d', norm(path), lnum)
end

-- ------------------------------------------------------------ drawers

local function headline_above(lines, lnum)
  for l = math.min(lnum, #lines), 1, -1 do
    local stars = lines[l]:match('^(%*+)%s')
    if stars then return l, #stars end
  end
end

local function is_planning(t)
  return t and (t:match('^%s*SCHEDULED:') or t:match('^%s*DEADLINE:') or t:match('^%s*CLOSED:'))
end

-- :PROPERTIES: / :END: lines of headline h's drawer, or nil plus the line a new
-- drawer goes before.
local function find_drawer(lines, h)
  local l = h + 1
  if is_planning(lines[l]) then l = l + 1 end
  if lines[l] and lines[l]:match('^%s*:PROPERTIES:%s*$') then
    for e = l + 1, #lines do
      if lines[e]:match('^%s*:END:%s*$') then return l, e end
      if lines[e]:match('^%*+%s') then break end
    end
  end
  return nil, nil, l
end

local function has_token(val, token)
  for t in val:gmatch('%S+') do
    if t == token then return true end
  end
  return false
end

-- Add token to the SC_DEFINES of the heading above lnum in buffer b.
-- Returns true when the buffer changed.
function M.add_token(b, lnum, token)
  local lines = vim.api.nvim_buf_get_lines(b, 0, -1, false)
  local h, level = headline_above(lines, lnum)
  if not h then return false end
  local ps, pe, at = find_drawer(lines, h)
  if ps then
    for l = ps + 1, pe - 1 do
      local lead, key, val = lines[l]:match('^(%s*):([%w_%-]+):%s*(.-)%s*$')
      if key and key:upper() == M.prop then
        if has_token(val, token) then return false end
        local new = (val == '') and token or (val .. ' ' .. token)
        vim.api.nvim_buf_set_lines(b, l - 1, l, false, { lead .. ':' .. M.prop .. ': ' .. new })
        return true
      end
    end
    local lead = lines[ps]:match('^(%s*)')
    vim.api.nvim_buf_set_lines(b, pe - 1, pe - 1, false, { lead .. ':' .. M.prop .. ': ' .. token })
    return true
  end
  local lead = string.rep(' ', level + 1)
  vim.api.nvim_buf_set_lines(b, at - 1, at - 1, false,
    { lead .. ':PROPERTIES:', lead .. ':' .. M.prop .. ': ' .. token, lead .. ':END:' })
  return true
end

-- Called from sclang (Origin.prNotifyStamped) via SCNvim.luaeval.
function M.stamped(path, lnum, token)
  vim.schedule(function()
    if not path:match('%.org$') then return end
    local b = buf_for(path)
    if not b then return end
    M.add_token(b, lnum, token)
  end)
end

-- ------------------------------------------------------------ lookup

-- escape for rg (Rust regex)
local function rx_escape_re(s) return (s:gsub('[%^%$%(%)%.%[%]%*%+%?%{%}%|\\]', '\\%0')) end

local function rx_escape(s) return (s:gsub('[%^%$%(%)%%%.%[%]%*%+%-%?]', '%%%0')) end

-- token: "EventList:groove" for one kind, or "*:groove" for any kind.
local function token_matches(val, token)
  local kind, name = token:match('^(.-):(.+)$')
  for t in val:gmatch('%S+') do
    local k, n = t:match('^(.-):(.+)$')
    if n == name and (kind == '*' or k == kind) then return t end
  end
end

-- Org files searched on disk: the refile targets (a song can only be refiled
-- where it will still be found), archives excluded. Passed to rg as an explicit
-- list: walking the trees (NFS ~/home, big ~/tank/super) cost ~650ms, the list ~7ms.
M.fallback_targets = {
  '~/home/org_roam_files/*.org', '~/home/org_roam_files/office/*.org', '~/tank/super/Mandarin.org',
}

function M.files()
  local ok, cfg = pcall(require, 'orgmode.config')
  local targets = ok and cfg.org_refile_targets or nil
  if type(targets) == 'string' then targets = { targets } end
  -- before orgmode.setup() runs (it loads on ft=org) the option is unset
  if type(targets) ~= 'table' or #targets == 0 then targets = M.fallback_targets end
  local out = {}
  for _, pat in ipairs(targets) do
    for _, f in ipairs(vim.fn.glob(pat, false, true)) do
      if not f:match('archive') then out[#out + 1] = norm(f) end
    end
  end
  return out
end

-- Every drawer line holding token: { filename, lnum (drawer line), head, token }.
function M.find(token)
  local hits, seen = {}, {}
  local prop_rx = '^%s*:' .. M.prop .. ':%s*(.-)%s*$'
  local function push(path, lnum, text, lines)
    local val = text:match(prop_rx)
    local t = val and token_matches(val, token)
    if t then
      hits[#hits + 1] = { filename = path, lnum = lnum, token = t, lines = lines }
    end
  end
  for _, b in ipairs(vim.api.nvim_list_bufs()) do
    local p = vim.api.nvim_buf_get_name(b)
    if vim.api.nvim_buf_is_loaded(b) and p:match('%.org$') then
      p = norm(p)
      seen[p] = true
      local lines = vim.api.nvim_buf_get_lines(b, 0, -1, false)
      for i, t in ipairs(lines) do
        if t:find(':' .. M.prop .. ':', 1, true) then push(p, i, t, lines) end
      end
    end
  end
  local name = token:match(':(.+)$')
  local files = {}
  for _, f in ipairs(M.files()) do
    if not seen[f] then files[#files + 1] = f end
  end
  if #files == 0 then return hits end
  local cmd = { 'rg', '--no-heading', '--with-filename', '-n', '--no-messages',
    '-e', ':' .. M.prop .. ':.*[ \\t:]' .. name .. '([ \\t]|$)' }
  vim.list_extend(cmd, files)
  for _, l in ipairs(vim.fn.systemlist(cmd)) do
    local path, lnum, text = l:match('^(.-):(%d+):(.*)$')
    if path and not seen[norm(path)] then push(norm(path), tonumber(lnum), text) end
  end
  return hits
end

-- Best line inside the heading that owns drawer line d: the first src-block
-- line mentioning \name or 'name', else the heading itself.
local function target_line(lines, d, name)
  local h, level = headline_above(lines, d)
  local pat = { '\\' .. rx_escape(name) .. '%f[^%w_]', "'" .. rx_escape(name) .. "'" }
  local in_src = false
  for l = d + 1, #lines do
    local t = lines[l]
    local stars = t:match('^(%*+)%s')
    if stars and #stars <= level then break end
    local low = t:lower()
    if low:match('^%s*#%+begin_src') then in_src = true
    elseif low:match('^%s*#%+end_src') then in_src = false
    elseif in_src and not t:match('^%s*//') then
      for _, p in ipairs(pat) do
        if t:find(p) then return l end
      end
    end
  end
  return h or d
end

local function jump(path, lnum)
  vim.cmd("normal! m'")
  local b = vim.fn.bufnr(path)
  if b ~= -1 and vim.api.nvim_buf_is_loaded(b) then
    if b ~= vim.api.nvim_get_current_buf() then vim.cmd('buffer ' .. b) end
  else
    vim.cmd('edit ' .. vim.fn.fnameescape(path))
  end
  lnum = math.min(lnum, vim.api.nvim_buf_line_count(0))
  vim.api.nvim_win_set_cursor(0, { lnum, 0 })
  vim.cmd('normal! zvzz^')
end

local function jump_hit(h)
  local name = h.token:match(':(.+)$')
  local lines = h.lines or vim.fn.readfile(h.filename)
  jump(h.filename, target_line(lines, h.lnum, name))
end

local function heading_text(h)
  local lines = h.lines or vim.fn.readfile(h.filename)
  local hl = headline_above(lines, h.lnum)
  return hl and vim.trim(lines[hl]) or ''
end

-- Jump to the drawer holding token. Returns true when there was one.
function M.goto_token(token)
  local hits = M.find(token)
  if #hits == 0 then return false end
  if #hits == 1 then jump_hit(hits[1]) return true end
  vim.ui.select(hits, {
    prompt = 'Origin ' .. token,
    format_item = function(h)
      return string.format('%-14s %s:%d  %s', h.token, vim.fn.fnamemodify(h.filename, ':t'),
        h.lnum, heading_text(h))
    end,
  }, function(h) if h then jump_hit(h) end end)
  return true
end

-- ------------------------------------------------------------ named blocks

-- #+NAME: lines (Block.sc): { filename, lnum (first body line), name }.
-- name "EventList:groove" matches exactly; a bare "groove" matches any
-- Class:groove and a plain #+NAME: groove. Names are case-sensitive.
-- variants: also versions of the name, i.e. the name followed by a digit or _
-- (groove1, groove_b, groove2_short; not grooveWithInAMoment), with h.exact
-- telling them apart.
-- Loaded buffers first (unsaved edits), rg over the refile targets for the rest.
function M.find_named(name, variants)
  local hits, seen = {}, {}
  local qualified = name:find(':', 1, true) ~= nil
  -- 'exact', 'variant' or nil
  local function matches(n)
    for _, cand in ipairs({ n, (not qualified) and n:match(':(.+)$') or nil }) do
      if cand == name then return 'exact' end
      if variants and cand:sub(1, #name) == name and cand:sub(#name + 1):match('^[%d_]') then
        return 'variant'
      end
    end
  end
  local function body_line(lines, l)
    for i = l + 1, math.min(#lines, l + 10) do
      local low = lines[i]:lower()
      if low:match('^%s*#%+begin_src') then return i + 1 end
      if not low:match('^%s*#%+') then return nil end
    end
  end
  local function scan(path, lines)
    for i, t in ipairs(lines) do
      local n = t:match('^%s*#%+[nN][aA][mM][eE]:%s*(%S+)%s*$')
      local m = n and matches(n)
      if m then
        local b = body_line(lines, i)
        if b then hits[#hits + 1] = { filename = path, lnum = b, name = n, exact = m == 'exact' } end
      end
    end
  end
  for _, b in ipairs(vim.api.nvim_list_bufs()) do
    local p = vim.api.nvim_buf_get_name(b)
    if vim.api.nvim_buf_is_loaded(b) and p:match('%.org$') then
      p = norm(p)
      seen[p] = true
      scan(p, vim.api.nvim_buf_get_lines(b, 0, -1, false))
    end
  end
  local files = {}
  for _, f in ipairs(M.files()) do
    if not seen[f] then files[#files + 1] = f end
  end
  if #files > 0 then
    local rx = '^\\s*#\\+[Nn][Aa][Mm][Ee]:\\s*' .. (qualified and '' or '(\\S+:)?')
      .. rx_escape_re(name) .. (variants and '([_0-9]\\S*)?' or '') .. '\\s*$'
    local cmd = { 'rg', '-l', '--no-messages', '-e', rx }
    vim.list_extend(cmd, files)
    for _, f in ipairs(vim.fn.systemlist(cmd)) do scan(norm(f), vim.fn.readfile(f)) end
  end
  return hits
end

-- One exact match and no versions: jump. Otherwise a picker, exact first, then
-- versions in name order (groove, groove1, groove2, groove_b).
function M.goto_named(name)
  local hits = M.find_named(name, true)
  if #hits == 0 then return false end
  if #hits == 1 then jump(hits[1].filename, hits[1].lnum) return true end
  table.sort(hits, function(a, b)
    if a.exact ~= b.exact then return a.exact end
    if a.name ~= b.name then return a.name < b.name end
    return a.filename < b.filename
  end)
  vim.ui.select(hits, {
    prompt = 'Block ' .. name,
    format_item = function(h)
      return string.format('%-24s %s:%d', h.name, vim.fn.fnamemodify(h.filename, ':t'), h.lnum)
    end,
  }, function(h) if h then jump(h.filename, h.lnum) end end)
  return true
end

-- Called from sclang (Object:makeBlock): text into a register, linewise.
function M.set_register(reg, text)
  vim.schedule(function()
    vim.fn.setreg(reg, text, 'l')
    vim.notify('Origin: block in register ' .. reg .. ' ("' .. reg .. 'p)', vim.log.levels.INFO)
  end)
end

-- Called from sclang (Block:open).
function M.open_block(path, lnum, name)
  vim.schedule(function()
    if M.goto_named(name) then return end
    if path ~= '' and vim.fn.filereadable(path) == 1 then jump(path, math.max(lnum, 1)) return end
    vim.notify('Origin: no #+NAME: ' .. name, vim.log.levels.WARN)
  end)
end

-- The one lookup path. Both entry points come here:
--   <localleader>ed  -> eventlist_jump.goto_definition -> open_name(name)
--   Origin:open (SC) -> M.open                         -> open_name(name, kind, hint)
-- Order: #+NAME: block (Block.sc); :SC_DEFINES: drawer; then hint {path=, lnum=} (SC's recorded location);
-- then, for EventLists (kind nil or 'EventList'), eventlist_jump's regex definition search.
function M.open_name(name, kind, hint)
  if M.goto_named(kind and (kind .. ':' .. name) or name) then return true end
  if M.goto_token((kind or '*') .. ':' .. name) then return true end
  if hint and hint.path and hint.path ~= '' and vim.fn.filereadable(hint.path) == 1 then
    jump(hint.path, math.max(hint.lnum or 1, 1))
    return true
  end
  if (kind == nil or kind == 'EventList') and require('super.eventlist_jump').regex_definition(name) then
    return true
  end
  vim.notify('Origin: nothing found for ' .. (kind or '*') .. ':' .. name, vim.log.levels.WARN)
  return false
end

-- Called from sclang (Origin:open via SCNvim.luaeval).
function M.open(path, lnum, token, name)
  vim.schedule(function()
    M.open_name(name, token:match('^(.-):'), { path = path, lnum = lnum })
  end)
end

return M

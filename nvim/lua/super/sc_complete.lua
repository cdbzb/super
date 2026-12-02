--- blink.cmp source: SuperCollider method completion after `.`
---
--- Infers the receiver's class from the text before the dot and asks the live
--- scnvim sclang for every method it responds to (own class first, Object last).
---   Foo.        class methods of Foo (Meta_Foo chain)
---   ~foo.       class of the live value of ~foo
---   x.          class of interpreter variable x (single letter)
---   [..] "" \sym 1 1.0 {..} $c   literal classes
---   anything else   every method name in the library (cached per session)
--- The SC query (sc_complete.scd) writes its result to a temp file and returns the
--- path, because scnvim's eval reply is a single UDP datagram (macOS caps 9216 B).

local M = {}

local scd_path = (debug.getinfo(1, 'S').source:sub(2):gsub('%.lua$', '.scd'))
local scd_code
local unknown_cache
local mark_unknown
local pending_eval -- expression for the next get_completions (set by eval_complete)
local TIMEOUT_MS = 2000

local pseudo = {
  thisProcess = 'Main', thisThread = 'Thread', thisFunction = 'Function',
  currentEnvironment = 'Environment', topEnvironment = 'Environment',
  ['nil'] = 'Nil', ['true'] = 'True', ['false'] = 'False', inf = 'Float', pi = 'Float',
}

--- Classify the receiver expression `before` (line text up to, not including, the dot).
--- Returns kind, name  (kind: 'class' | 'lit' | 'env' | 'ivar' | 'unknown')
function M.receiver(before)
  if before:match('%$.$') then return 'lit', 'Char' end
  if before:match('"$') then return 'lit', 'String' end
  if before:match("'$") or before:match('\\[%w_]*$') then return 'lit', 'Symbol' end
  if before:match('}$') then return 'lit', 'Function' end
  if before:match(']$') then
    local pre = before:match('(.?)%b[]$')
    if pre and (pre == '' or pre == '#' or not pre:match('[%w_%)%]]')) then return 'lit', 'Array' end
    return 'unknown'
  end
  local pre, float = before:match('(.?)(%d+%.%d+)$')
  if float and not pre:match('[%w_]') then return 'lit', 'Float' end
  local tilde, tok = before:match('(~?)([%w_]+)$')
  if not tok then return 'unknown' end
  local prev = before:sub(1, #before - #tok - #tilde):sub(-1)
  if prev == '.' then return 'unknown' end -- chained call: receiver type unknown
  if tilde == '~' then return 'env', tok end
  if tok:match('^%d+$') then
    if prev:match('[%w_]') then return 'unknown' end
    return 'lit', 'Integer'
  end
  if tok:match('^%u') then return 'class', tok end
  if pseudo[tok] then return 'lit', pseudo[tok] end
  if tok:match('^%l$') then return 'ivar', tok end
  return 'unknown'
end

local function parse(path)
  local f = io.open(path, 'r')
  if not f then return nil end
  local header = f:read('*l') or ''
  local cls = header:sub(2)
  local kind = require('blink.cmp.types').CompletionItemKind.Method
  local items = {}
  for line in f:lines() do
    local name, owner, args, depth = line:match('^([^\t]*)\t([^\t]*)\t([^\t]*)\t(%d+)$')
    if args then args = args:gsub(": %[%]", "") end
    if name then
      local d = tonumber(depth)
      local owner_disp = owner:gsub('^Meta_', '*')
      items[#items + 1] = {
        label = name,
        kind = kind,
        insertText = name,
        sortText = string.format('%02d%s', d, name),
        labelDetails = { description = owner_disp },
        detail = string.format('%s.%s(%s)', owner_disp, name, args),
      }
    end
  end
  f:close()
  os.remove(path)
  return items, cls
end

local function query(kind, name, cb)
  local sclang = require('scnvim.sclang')
  if not scd_code then
    local f = assert(io.open(scd_path, 'r'))
    scd_code = f:read('*a')
    f:close()
  end
  local out = vim.fn.tempname() .. '.tsv'
  -- name travels as char codes: it may be an arbitrary expression (kind 'eval'),
  -- and scnvim wraps the whole command in an SC string literal
  local codes = {}
  for i = 1, #(name or '') do codes[i] = tostring(name:byte(i)) end
  local sc_name = string.format('String.newFrom([%s].collect(_.asAscii))', table.concat(codes, ','))
  local expr = string.format("(%s).value('%s', %s, '%s')", scd_code, kind, sc_name, out)
  local done = false
  local function finish(items, cls)
    if done then return end
    done = true
    cb(items or {}, cls)
  end
  sclang.eval(expr, function(path)
    if type(path) ~= 'string' then return finish() end
    finish(parse(path))
  end)
  vim.defer_fn(finish, TIMEOUT_MS)
  return function() done = true end
end

--- Tag all-methods items as guesses: `?` before the owner classes, a note in the
--- docs, and a score penalty that puts them below tags/buffer words.
function mark_unknown(items)
  for _, it in ipairs(items) do
    it.labelDetails.description = '? ' .. it.labelDetails.description
    it.documentation = 'Receiver type unknown: every method with this name in the library.\n'
      .. 'Defined in: ' .. it.labelDetails.description:sub(3) .. '\n<M-.> evaluates the receiver for an exact list.'
    it.score_offset = -10
  end
  return items
end

local Source = {}
Source.__index = Source

function Source.new(opts) return setmetatable({ opts = opts or {} }, Source) end

function Source:enabled()
  if vim.bo.filetype ~= 'supercollider' then return false end
  local ok, sclang = pcall(require, 'scnvim.sclang')
  return ok and sclang.is_running()
end

function Source:get_trigger_characters() return { '.' } end

function Source:get_completions(ctx, callback)
  local before = ctx.line:sub(1, ctx.bounds.start_col - 1)
  local empty = { items = {}, is_incomplete_forward = false, is_incomplete_backward = false }
  if before:sub(-1) ~= '.' or before:sub(-2) == '..' then
    callback(empty)
    return
  end
  before = before:sub(1, -2)
  -- a dot right after digits with no receiver char before is a float being typed
  if before:match('^%s*$') then callback(empty) return end

  local kind, name
  if pending_eval then
    kind, name, pending_eval = 'eval', pending_eval, nil
  else
    kind, name = M.receiver(before)
  end
  local keyword = ctx.line:sub(ctx.bounds.start_col, ctx.bounds.start_col + ctx.bounds.length - 1)
  local function respond(items)
    callback({ items = items, is_incomplete_forward = false, is_incomplete_backward = false })
  end
  -- Unknown receiver: the all-methods list is only a guess, so it stays hidden until a
  -- character is typed (is_incomplete_forward makes blink ask again on that keystroke).
  local function respond_unknown(items)
    if keyword == '' then
      callback({ items = {}, is_incomplete_forward = true, is_incomplete_backward = false })
    else
      respond(items)
    end
  end
  if kind == 'unknown' and unknown_cache then return respond_unknown(unknown_cache) end
  return query(kind, name, function(items, cls)
    if kind == 'eval' then
      if cls == '!' then
        vim.notify('sc_complete: could not evaluate ' .. name .. ' (see post window)', vim.log.levels.WARN)
      else
        vim.api.nvim_echo({ { name .. ' → ' .. (cls or '?'), 'Comment' } }, false, {})
      end
      return respond(items)
    end
    -- '?' = all-methods list (unknown receiver, or ~env / x holding nil)
    if cls == '?' then
      unknown_cache = mark_unknown(items)
      return respond_unknown(unknown_cache)
    end
    respond(items)
  end)
end

--- Walk back from the end of `before` over one postfix expression:
--- words, `.` chains, call/index groups, string/symbol literals, `~env`, `\\sym`, `#[..]`.
--- Returns the expression text, or nil. Single line only.
function M.receiver_expr(before)
  local pairs_ = { [')'] = '(', [']'] = '[', ['}'] = '{' }
  local i = #before
  while i > 0 and before:sub(i, i):match('%s') do i = i - 1 end
  local stop = i
  local function ch(k) return before:sub(k, k) end
  local function skip_quote(k, q) -- k at closing quote
    k = k - 1
    while k > 0 and not (ch(k) == q and ch(k - 1) ~= '\\') do k = k - 1 end
    return k > 0 and k - 1 or nil
  end
  local function skip_group(k) -- k at closer
    local depth = 0
    while k > 0 do
      local c = ch(k)
      if c == '"' or c == "'" then
        k = skip_quote(k, c)
        if not k then return nil end
      else
        if pairs_[c] then depth = depth + 1
        elseif c == '(' or c == '[' or c == '{' then
          depth = depth - 1
          if depth == 0 then return k - 1 end
        end
        k = k - 1
      end
    end
    return nil
  end
  local function skip_word(k)
    while k > 0 and ch(k):match('[%w_]') do k = k - 1 end
    if k > 0 and (ch(k) == '~' or ch(k) == '\\') then k = k - 1 end
    return k
  end
  while i > 0 do
    local c = ch(i)
    if pairs_[c] then
      local opener = ch((skip_group(i) or -1) + 1)
      i = skip_group(i)
      if not i then return nil end
      if opener == '[' and ch(i) == '#' then i = i - 1
      elseif i > 0 and ch(i):match('[%w_]') then i = skip_word(i) end -- call foo(..) / index a[..]
    elseif c == '"' or c == "'" then
      i = skip_quote(i, c)
      if not i then return nil end
    elseif c:match('[%w_]') then
      i = skip_word(i)
    else
      break
    end
    if i > 1 and ch(i) == '.' and ch(i - 1) ~= '.' then i = i - 1 else break end
  end
  local expr = before:sub(i + 1, stop)
  return expr ~= '' and expr or nil
end

--- Insert-mode hotkey: evaluate the receiver before the dot in the live sclang and
--- complete with its class's methods. Inserts the dot if not typed yet.
--- NB: the receiver really runs (t.play. would play).
function M.eval_complete()
  local row, col = unpack(vim.api.nvim_win_get_cursor(0))
  local line = vim.api.nvim_get_current_line()
  local upto = line:sub(1, col)
  local kw = upto:match('[%w_]*$')
  local pre = upto:sub(1, #upto - #kw)
  if pre:sub(-1) ~= '.' then
    -- no dot yet: whole thing before the cursor is the receiver
    vim.api.nvim_buf_set_text(0, row - 1, col, row - 1, col, { '.' })
    vim.api.nvim_win_set_cursor(0, { row, col + 1 })
    pre, kw = upto .. '.', ''
  end
  local expr = M.receiver_expr(pre:sub(1, -2))
  if not expr then
    vim.notify('sc_complete: no receiver expression before the dot', vim.log.levels.WARN)
    return
  end
  pending_eval = expr
  local cmp = require('blink.cmp')
  cmp.hide()
  cmp.show({ providers = { 'sc_methods' } })
end

--- Drop the cached all-methods list (call after a recompile).
function M.clear_cache() unknown_cache = nil end

M.new = Source.new
setmetatable(M, { __index = Source })
return M

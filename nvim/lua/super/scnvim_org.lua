-- Org-aware scnvim send-block.
-- In a #+begin_src ... #+end_src block, find the enclosing ( ... ) clamped to
-- the fence; if there are no enclosing parens, send the whole block body.
-- Outside a src block, defer to scnvim's stock send_block.
local M = {}

local function line(l)
  return (vim.api.nvim_buf_get_lines(0, l - 1, l, false)[1] or '')
end

-- 1-indexed [first, last] body lines of the src block the cursor sits in, or nil.
local function src_body_range()
  local cur = vim.api.nvim_win_get_cursor(0)[1]
  local total = vim.api.nvim_buf_line_count(0)
  local bstart
  for l = cur, 1, -1 do
    local t = line(l):lower()
    if t:match('^%s*#%+begin_src') then bstart = l break end
    if l < cur and t:match('^%s*#%+end_src') then return nil end
  end
  if not bstart then return nil end
  local bend
  for l = cur, total do
    if line(l):lower():match('^%s*#%+end_src') then bend = l break end
  end
  if not bend or bstart + 1 > bend - 1 then return nil end
  return bstart + 1, bend - 1
end

-- Enclosing ( ... ) clamped to [lo, hi]. Returns sline, eline, ecol or nil.
local function paren_block(lo, hi)
  local skip = [[synIDattr(synID(line('.'),col('.'),0),'name') =~? 'scLineComment\|scComment\|scString\|scSymbol']]
  local save = vim.fn.getcurpos()
  local cur = save[2]
  -- climb to the outermost enclosing open paren (track its column: the forward
  -- match search must start ON the paren, not at column 1, or it counts the
  -- paren as a nested open and never finds the close).
  vim.fn.cursor(cur, 1)
  local sline, scol
  local sp = vim.fn.searchpairpos('(', '', ')', 'nbW', skip, lo)
  while sp[1] > 0 do
    sline, scol = sp[1], sp[2]
    vim.fn.cursor(sp[1], sp[2])
    sp = vim.fn.searchpairpos('(', '', ')', 'nbW', skip, lo)
  end
  if not sline then
    -- no enclosing open above the cursor: take the next open at/after it
    vim.fn.cursor(cur, 1)
    local fp = vim.fn.searchpos('(', 'cnW', hi)
    if fp[1] == 0 then vim.fn.setpos('.', save) return nil end
    sline, scol = fp[1], fp[2]
  end
  vim.fn.cursor(sline, scol)
  local ep = vim.fn.searchpairpos('(', '', ')', 'nW', skip, hi)
  vim.fn.setpos('.', save)
  if ep[1] == 0 then return nil end
  return sline, ep[1], ep[2]
end

function M.send_block()
  local editor = require('scnvim.editor')
  local lo, hi = src_body_range()
  if not lo then
    return editor.send_block() -- not in a src block: stock behavior
  end
  local a, b, ecol = paren_block(lo, hi)
  if not a then a, b = lo, hi end -- no parens: whole block body
  local lines = vim.api.nvim_buf_get_lines(0, a - 1, b, false)
  if ecol then -- trim trailing past the closing paren (mirrors scnvim)
    lines[#lines] = lines[#lines]:sub(1, ecol)
  end
  -- tell sclang which block this is (Origin.sc); appended, so no line shifts
  local sent = vim.list_extend({}, lines)
  local mark = require('super.origin').marker(0, a)
  if mark then sent[#sent] = sent[#sent] .. mark end
  editor.on_send(sent)
  local ns = vim.api.nvim_create_namespace('scnvim_flash')
  pcall(vim.highlight.range, 0, ns, 'SCNvimEval', { a - 1, 0 }, { b - 1, #lines[#lines] }, { inclusive = true })
  vim.defer_fn(function() vim.api.nvim_buf_clear_namespace(0, ns, 0, -1) end, 150)
end

-- Arm AudioItem + MIDIItem, then send the block (org-aware).
function M.arm_send_block()
  require('scnvim').send('AudioItem.armed = true; MIDIItem.armed = true')
  M.send_block()
end

-- ---------------------------------------------------------------------------
-- Indentation inside supercollider src blocks.
--
-- Ports scvim's GetSCIndent (relative: prev non-blank line's indent +/- one
-- shiftwidth based on trailing/leading brackets) but clamps the "previous
-- line" lookup to the src-block body, and anchors the block's first content
-- line at its existing indent so we don't fight the user's base indentation.
-- Outside an sc src block we delegate to org's own indentexpr.

-- Vim regexes (bracketed to avoid Lua escaping); evaluated via vim.fn.match.
local PAT_BARE_OPEN = [==[^($]==] -- prev line is a lone "(" -> keep indent
local PAT_OPENS = [==[\(\/\/.*\)\@\<![[({]\s*\([^])}]*\)\=$]==] -- ends in an open bracket, not in a // comment
local PAT_CLOSE = [==[\v^\s*[)}\]]]==] -- current line starts with a closing bracket

-- If lnum is strictly inside a #+begin_src supercollider block, return the
-- block's first body line (1-indexed). Otherwise nil.
local function sc_block_body_start(lnum)
  local cur = line(lnum):lower()
  if cur:match('^%s*#%+begin_src') or cur:match('^%s*#%+end_src') then return nil end
  local total = vim.api.nvim_buf_line_count(0)
  local bstart
  for l = lnum - 1, 1, -1 do
    local t = line(l):lower()
    if t:match('^%s*#%+end_src') then return nil end
    local lang = t:match('^%s*#%+begin_src%s+(%S+)')
    if lang then
      if lang == 'supercollider' or lang == 'sclang' or lang == 'sc' then
        bstart = l + 1
      end
      break
    end
  end
  if not bstart then return nil end
  for l = lnum, total do
    if line(l):lower():match('^%s*#%+end_src') then return bstart end
  end
  return nil
end

function M.indentexpr()
  local lnum = vim.v.lnum
  local body_lo = sc_block_body_start(lnum)
  if not body_lo then
    local orig = vim.b.scnvim_org_orig_indentexpr
    if orig and orig ~= '' then
      local ok, v = pcall(vim.fn.eval, orig)
      if ok and type(v) == 'number' then return v end
    end
    return -1
  end
  local sw = vim.fn.shiftwidth()
  local cur = vim.fn.getline(lnum)
  local p = vim.fn.prevnonblank(lnum - 1)
  if p < body_lo then
    return vim.fn.indent(lnum) -- first content line: anchor at current indent
  end
  local prev = vim.fn.getline(p)
  local ind = vim.fn.indent(p)
  if vim.fn.match(prev, PAT_BARE_OPEN) >= 0 then return ind end
  if vim.fn.match(prev, PAT_OPENS) >= 0 then ind = ind + sw end
  if vim.fn.match(cur, PAT_CLOSE) >= 0 then ind = ind - sw end
  return ind < 0 and 0 or ind
end

-- Buffer-local override of ,. in org buffers (scheduled to run after scnvim's
-- own FileType-applied keymap on the same event), plus the sc-aware indentexpr.
function M.setup()
  vim.api.nvim_create_autocmd('FileType', {
    pattern = 'org',
    callback = function(ev)
      vim.schedule(function()
        if not vim.api.nvim_buf_is_valid(ev.buf) then return end
        vim.keymap.set({ 'n', 'i' }, ',.', M.send_block,
          { buffer = ev.buf, desc = 'scnvim send block (org-aware)' })
        vim.keymap.set({ 'n', 'i' }, ',>', M.arm_send_block,
          { buffer = ev.buf, desc = 'arm Audio/MIDIItem + send block (org-aware)' })
        local cur = vim.bo[ev.buf].indentexpr or ''
        if not cur:match('scnvim_org') then
          vim.b[ev.buf].scnvim_org_orig_indentexpr = cur
        end
        vim.bo[ev.buf].indentexpr = 'v:lua.require("super.scnvim_org").indentexpr()'
      end)
    end,
  })
end

return M

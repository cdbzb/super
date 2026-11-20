-- Telescope picker for AmpSim models (~/tank/super/Trek/MW-Classes/Proteus.sc).
--
--   require('super.ampsim_picker').pick()                    -- Ndef(\amp), input \gtr
--   require('super.ampsim_picker').pick({ ndef = 'bass', input = 'bassIn' })
--
-- Moving the selection auditions the model on the Ndef (debounced). <CR> keeps
-- it, and makes the Ndef with AmpSim(...).play when it has no source yet.
-- Cancelling puts back the model that was loaded when the picker opened, if
-- this module knows it (it remembers what it last sent per Ndef).
-- <CR> inserts `AmpSim.load(\amp, "Model");` at the cursor (insert = false
-- to skip), yanks it to the " and + registers, or calls opts.on_choose(code, row)
-- instead of inserting if given.
-- In the prompt: <C-a> turns auditioning on and off.

local M = {}

M.index_path = vim.fn.expand('~/tank/super/Trek/MW-Classes/ampsim-models.scd')
M.debounce_ms = 250
M.current = {} -- ndef name -> model last sent from here

local function parse_index()
	local rows = {}
	local f = io.open(M.index_path, 'r')
	if not f then
		vim.notify('AmpSim picker: cannot read ' .. M.index_path, vim.log.levels.ERROR)
		return rows
	end
	for line in f:lines() do
		-- ["name", "pack", \kind, knob, cab, [t0, t1, t2]],
		local name, pack, kind, knob, cab, trim =
			line:match('^%s*%["([^"]+)",%s*"([^"]+)",%s*\\(%w+),%s*(%w+),%s*(%w+),%s*%[([^%]]*)%]')
		if name then
			table.insert(rows, {
				name = name, pack = pack, kind = kind,
				knob = knob == 'true', cab = (cab == 'nil') and nil or (cab == 'true'),
				trim = trim,
			})
		end
	end
	f:close()
	return rows
end

local function send(code)
	require('scnvim').send(code)
end

local function load_code(ndef, model)
	return string.format('AmpSim.load(\\%s, "%s", verbose: false)', ndef, model)
end

-- Audition only touches an Ndef that already exists.
local function audition(ndef, model)
	send(string.format('Ndef(\\%s).source.notNil.if { %s }', ndef, load_code(ndef, model)))
	M.current[ndef] = model
end

-- Commit: make the amp if it is missing, otherwise swap the model.
local function commit(ndef, input, model)
	send(string.format(
		'Ndef(\\%s).source.isNil.if { AmpSim(\\%s, \\%s, "%s").play } { AmpSim.load(\\%s, "%s") }',
		ndef, ndef, input, model, ndef, model))
	M.current[ndef] = model
end

function M.pick(opts)
	opts = opts or {}
	local ndef = opts.ndef or 'amp'
	local input = opts.input or 'gtr'
	local auditioning = opts.audition ~= false
	local original = M.current[ndef]
	-- Where <CR> inserts the code: the cursor when the picker opened.
	local origin_win = vim.api.nvim_get_current_win()
	local origin_buf = vim.api.nvim_get_current_buf()
	local origin_pos = vim.api.nvim_win_get_cursor(origin_win)

	local pickers = require('telescope.pickers')
	local finders = require('telescope.finders')
	local conf = require('telescope.config').values
	local actions = require('telescope.actions')
	local action_state = require('telescope.actions.state')
	local previewers = require('telescope.previewers')
	local entry_display = require('telescope.pickers.entry_display')

	local displayer = entry_display.create({
		separator = ' ',
		items = { { width = 40 }, { width = 6 }, { width = 4 }, { remaining = true } },
	})

	local function flags(r)
		return (r.knob and 'knob' or '') .. (r.cab == true and ' cab' or r.cab == false and ' nocab' or '')
	end

	local timer = (vim.uv or vim.loop).new_timer()
	local last_sent
	local function schedule_audition(model)
		if not auditioning or model == last_sent then return end
		timer:stop()
		timer:start(M.debounce_ms, 0, vim.schedule_wrap(function()
			last_sent = model
			audition(ndef, model)
		end))
	end

	local picker = pickers.new(opts, {
		prompt_title = string.format('AmpSim -> Ndef(\\%s)', ndef),
		finder = finders.new_table({
			results = parse_index(),
			entry_maker = function(r)
				return {
					value = r,
					ordinal = table.concat({ r.name, r.pack, r.kind, flags(r) }, ' '),
					display = function(e)
						local v = e.value
						return displayer({ v.name, { v.kind, 'Comment' }, { v.knob and 'knob' or '', 'Special' },
							{ v.pack, 'Comment' } })
					end,
				}
			end,
		}),
		sorter = conf.generic_sorter(opts),
		previewer = previewers.new_buffer_previewer({
			title = 'Model',
			define_preview = function(self, entry)
				local r = entry.value
				vim.api.nvim_buf_set_lines(self.state.bufnr, 0, -1, false, {
					'name   ' .. r.name,
					'pack   ' .. r.pack,
					'kind   ' .. r.kind,
					'knob   ' .. tostring(r.knob),
					'cab    ' .. tostring(r.cab),
					'trim   [' .. r.trim .. '] dB at knob 0, 0.5, 1',
					'',
					'audition ' .. (auditioning and 'on' or 'off') .. '  (<C-a>)',
					'',
					string.format('AmpSim(\\%s, \\%s, "%s").play;', ndef, input, r.name),
					string.format('AmpSim.load(\\%s, "%s");', ndef, r.name),
				})
			end,
		}),
		attach_mappings = function(prompt_bufnr, map)
			local chosen = false

			actions.select_default:replace(function()
				local entry = action_state.get_selected_entry()
				chosen = true
				timer:stop()
				actions.close(prompt_bufnr)
				if not entry then return end
				local model = entry.value.name
				commit(ndef, input, model)
				local code = string.format('AmpSim.load(\\%s, "%s");', ndef, model)
				vim.fn.setreg('"', code)
				vim.fn.setreg('+', code)
				if opts.on_choose then
					opts.on_choose(code, entry.value)
				elseif opts.insert ~= false and vim.api.nvim_buf_is_valid(origin_buf)
					and vim.bo[origin_buf].modifiable then
					vim.api.nvim_buf_set_text(origin_buf, origin_pos[1] - 1, origin_pos[2],
						origin_pos[1] - 1, origin_pos[2], { code })
					if vim.api.nvim_win_is_valid(origin_win) then
						vim.api.nvim_win_set_cursor(origin_win, { origin_pos[1], origin_pos[2] + #code })
					end
				else
					vim.notify('AmpSim: yanked ' .. code)
				end
			end)

			actions.close:enhance({
				post = function()
					timer:stop()
					if not timer:is_closing() then timer:close() end
					if not chosen and original and last_sent and last_sent ~= original then
						audition(ndef, original)
					end
				end,
			})

			map('i', '<C-a>', function()
				auditioning = not auditioning
				if not auditioning then timer:stop() end
				vim.notify('AmpSim audition ' .. (auditioning and 'on' or 'off'))
			end)
			return true
		end,
	})

	-- Audition on every selection change, whether or not the preview pane shows.
	-- set_selection fires repeatedly while results load, so only a change of
	-- entry counts. The entry selected on open is not auditioned.
	local seen
	last_sent = original
	local set_selection = picker.set_selection
	picker.set_selection = function(self, row)
		set_selection(self, row)
		local entry = self:get_selection()
		if not entry then return end
		local name = entry.value.name
		if seen == nil or name == seen then
			seen = name
			return
		end
		seen = name
		schedule_audition(name)
	end

	picker:find()
end

return M

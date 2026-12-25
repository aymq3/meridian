import * as lv from "lv"
import { app } from "lvapp"
import { label } from "/support_script/qjs/label.js"
import { cont } from "/support_script/qjs/cont.js"
import { encoder } from "/support_script/qjs/encoder.js"

// Meridian dashboard, 410x502 AMOLED. The crown cycles between clock, stats and timer.
// On the timer view, tap to set minutes with the crown, tap again to start.
//
// The runtime has no setTimeout, so the countdown compares against Date.now() on every second
// event. Views are switched by emptying labels, which uses only calls seen in stock watchfaces.

const ID_STEPS = 0;
const ID_CALORIES = 1;
const ID_HEART_RATE = 2;
const ID_BATTERY = 9;
const ID_HOUR = 12;
const ID_MINUTE = 13;
const ID_SECOND = 14;
const ID_DAY = 17;
const ID_WEEKDAY = 52;
const ID_DISTANCE = 146;
const ID_ENCODER = 411;

const CROWN_FORWARD = 17;
const CROWN_BACKWARD = 18;
const DEMAND_ENCODER = 5;
const EVENT_CLICKED = 6;

const ALIGN_LEFT = 0;
const ALIGN_CENTER = 1;
const ALIGN_RIGHT = 2;

const VIEW_CLOCK = 0;
const VIEW_STATS = 1;
const VIEW_TIMER = 2;
const VIEW_COUNT = 3;

const TIMER_IDLE = 0;
const TIMER_SETTING = 1;
const TIMER_RUNNING = 2;
const TIMER_PAUSED = 3;
const TIMER_DONE = 4;

const MIN_MINUTES = 1;
const MAX_MINUTES = 99;
const DEFAULT_MINUTES = 5;

const FONT = "HarmonyOS_Sans_SC_Regular";
// Order of the stock weekday images 00-06, which starts on Monday.
const WEEKDAYS = ["MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"];
const DOTS = ["\u2022 \u00b7 \u00b7", "\u00b7 \u2022 \u00b7", "\u00b7 \u00b7 \u2022"];
const TIMER_HINTS = ["Tap to set", "Turn crown, tap to start", "Tap to pause", "Tap to resume", "Time is up"];

function pad(value) {
	return value < 10 ? "0" + value : "" + value;
}

function textOf(id) {
	const text = lv.app_db_get_val_text(id);
	return text === undefined || text === null || text === "" ? "--" : "" + text;
}

class JW_MeridianDash extends app {
	constructor() {
		super(1);
	}

	start() {
		this.view = VIEW_CLOCK;
		this.timerState = TIMER_IDLE;
		this.minutes = DEFAULT_MINUTES;
		this.remainingMs = 0;
		this.deadline = 0;
		this.labels = [];

		const white = lv.color_make(0xff, 0xff, 0xff);
		const grey = lv.color_make(0x8a, 0x8a, 0x8e);
		const dim = lv.color_make(0x55, 0x55, 0x5a);
		const accent = lv.color_make(0x5a, 0xc8, 0xfa);
		const red = lv.color_make(0xff, 0x5a, 0x5f);

		// Clock (SRAM-safe font sizes <= 64 to avoid FreeType allocation crashes)
		this.add(VIEW_CLOCK, 40, 185, 150, 90, ALIGN_RIGHT, 64, white, ID_HOUR, () => this.twoDigits(ID_HOUR));
		this.add(VIEW_CLOCK, 190, 185, 30, 90, ALIGN_CENTER, 56, dim, -1, () => ":");
		this.add(VIEW_CLOCK, 220, 185, 150, 90, ALIGN_LEFT, 64, white, ID_MINUTE, () => this.twoDigits(ID_MINUTE));
		this.add(VIEW_CLOCK, 105, 295, 100, 44, ALIGN_RIGHT, 28, accent, ID_WEEKDAY, () => this.weekday());
		this.add(VIEW_CLOCK, 217, 295, 90, 44, ALIGN_LEFT, 28, grey, ID_DAY, () => textOf(ID_DAY));
		this.add(VIEW_CLOCK, 105, 115, 200, 40, ALIGN_CENTER, 24, grey, ID_BATTERY, () => textOf(ID_BATTERY) + "%");

		// Stats
		this.addStat(75, "Steps", white, ID_STEPS);
		this.addStat(165, "Heart rate", red, ID_HEART_RATE);
		this.addStat(255, "Calories", white, ID_CALORIES);
		this.addStat(345, "Distance", white, ID_DISTANCE);

		// Timer
		this.add(VIEW_TIMER, 105, 110, 200, 44, ALIGN_CENTER, 28, accent, -1, () => "Timer");
		this.add(VIEW_TIMER, 35, 185, 340, 90, ALIGN_CENTER, 64, white, ID_SECOND, () => this.timerText());
		this.add(VIEW_TIMER, 35, 295, 340, 40, ALIGN_CENTER, 24, grey, -1, () => TIMER_HINTS[this.timerState]);
		this.add(VIEW_TIMER, 105, 375, 200, 44, ALIGN_CENTER, 28, red, -1, () => this.canReset() ? "Reset" : "");

		// Shared by all views; it also carries the crown binding.
		const dots = this.add(-1, 105, 440, 200, 40, ALIGN_CENTER, 34, dim, -1, () => DOTS[this.view]);

		// Transparent touch areas above the labels. Page glue keeps system swipes working.
		this.tapArea = this.addTouchArea(0, 90, 410, 270, () => this.onTap());
		this.resetArea = this.addTouchArea(85, 360, 240, 74, () => this.onReset());

		const self = this;
		dots.bind(ID_ENCODER, function (idx, val) {
			const action = lv.app_db_get_val_enum(ID_ENCODER);
			if (action == CROWN_FORWARD) self.onCrown(1);
			else if (action == CROWN_BACKWARD) self.onCrown(-1);
		});

		this.encoder = new encoder(this.root());
		this.render();
	}

	resume() {
		lv.app_set_data_demand(DEMAND_ENCODER, 1);
		this.encoder.release();
		this.render();
	}

	pause() {
		this.task();
		lv.app_set_data_demand(DEMAND_ENCODER, 0);
		this.encoder.request();
	}

	// Creates a label that shows text() while its view is active; view -1 means always.
	add(view, x, y, width, height, align, size, color, dataId, text) {
		const widget = new label(this.root());
		widget.set_pos(x, y);
		widget.set_size(width, height);
		widget.set_align(align);
		widget.set_fixed_font(size, color, FONT, 0);
		widget.set_click(0);
		const entry = { view: view, widget: widget, text: text, shown: null };
		this.labels.push(entry);
		if (dataId >= 0) {
			const self = this;
			widget.bind(dataId, function (idx, val) {
				self.renderLabel(entry);
			});
		}
		return widget;
	}

	addStat(y, title, color, dataId) {
		const grey = lv.color_make(0x8a, 0x8a, 0x8e);
		this.add(VIEW_STATS, 60, y + 14, 150, 40, ALIGN_LEFT, 28, grey, -1, () => title);
		this.add(VIEW_STATS, 200, y, 155, 60, ALIGN_RIGHT, 46, color, dataId, () => textOf(dataId));
	}

	addTouchArea(x, y, width, height, onClick) {
		const area = new cont(this.root());
		area.set_pos(x, y);
		area.set_size(width, height);
		area.set_click(1);
		area.set_page_glue(1);
		area.set_event_cb(function (event) {
			if (event == EVENT_CLICKED) onClick();
		});
		return area;
	}

	render() {
		this.updateTimer();
		for (let i = 0; i < this.labels.length; i++) this.renderLabel(this.labels[i]);
	}

	// Skips unchanged text, so hidden and idle labels cost no redraw.
	renderLabel(entry) {
		const visible = entry.view < 0 || entry.view == this.view;
		// Runs in the background too, so that the timer finishes while another view is open.
		if (entry.view == VIEW_TIMER && this.updateTimer()) {
			this.render();
			return;
		}
		const text = visible ? entry.text() : "";
		if (text === entry.shown) return;
		entry.shown = text;
		entry.widget.set_text(text);
	}

	twoDigits(id) {
		const text = textOf(id);
		return text.length == 1 ? "0" + text : text;
	}

	weekday() {
		return WEEKDAYS[lv.app_db_get_val_enum(ID_WEEKDAY)] || "";
	}

	onCrown(direction) {
		if (this.view == VIEW_TIMER && this.timerState == TIMER_SETTING) {
			this.minutes = Math.min(MAX_MINUTES, Math.max(MIN_MINUTES, this.minutes + direction));
		} else {
			this.view = (this.view + direction + VIEW_COUNT) % VIEW_COUNT;
		}
		this.render();
	}

	onTap() {
		if (this.view != VIEW_TIMER) return;
		if (this.timerState == TIMER_IDLE) {
			this.timerState = TIMER_SETTING;
		} else if (this.timerState == TIMER_SETTING) {
			this.runFor(this.minutes * 60000);
		} else if (this.timerState == TIMER_RUNNING) {
			this.remainingMs = Math.max(0, this.deadline - Date.now());
			this.timerState = TIMER_PAUSED;
		} else if (this.timerState == TIMER_PAUSED) {
			this.runFor(this.remainingMs);
		} else {
			this.timerState = TIMER_IDLE;
		}
		this.render();
	}

	onReset() {
		if (this.view != VIEW_TIMER || !this.canReset()) return;
		this.timerState = TIMER_IDLE;
		this.render();
	}

	canReset() {
		return this.timerState != TIMER_IDLE;
	}

	runFor(durationMs) {
		this.deadline = Date.now() + durationMs;
		this.timerState = TIMER_RUNNING;
	}

	// Returns true if the countdown just ended, in which case it also opens the timer view.
	updateTimer() {
		if (this.timerState != TIMER_RUNNING || Date.now() < this.deadline) return false;
		this.timerState = TIMER_DONE;
		this.view = VIEW_TIMER;
		return true;
	}

	timerText() {
		let ms = this.minutes * 60000;
		if (this.timerState == TIMER_RUNNING) ms = Math.max(0, this.deadline - Date.now());
		else if (this.timerState == TIMER_PAUSED) ms = this.remainingMs;
		else if (this.timerState == TIMER_DONE) ms = 0;
		const seconds = Math.ceil(ms / 1000);
		return pad(Math.floor(seconds / 60)) + ":" + pad(seconds % 60);
	}
}
globalThis.JW_MeridianDash = JW_MeridianDash;

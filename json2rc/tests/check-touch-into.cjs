// A touchExpression named after a number declared in resources.variables writes INTO that variable
// (one data id), so an expression written before the drag follows it during the drag. Named after a
// formula, or after nothing declared, it declares a new variable under the name as before.
const assert = require("node:assert/strict");
const { convertWithSymbols } = require("../build/Parser.js");
const FLOAT_CONSTANT = 80, TOUCH_EXPRESSION = 157;
// (An op is its code byte, then its data id as a big-endian int.)
const writes = (bytes, op, id) => { for (let i = 0; i + 5 <= bytes.length; i++) if (bytes[i] === op && ((bytes[i + 1] << 24 | bytes[i + 2] << 16 | bytes[i + 3] << 8 | bytes[i + 4]) >>> 0) === id) return true; return false; };
const doc = (vars) => ({ header: { width: 200, height: 200 }, resources: { variables: vars }, root: [{ canvas: { modifiers: [{ size: 100 }], commands: [
    { drawRect: { left: 0, top: 0, right: "@level", bottom: 10 } },
    { touchExpression: { name: "level", defaultValue: "@level", min: 0, max: 100, expression: "touchX()", touchMode: 6 } },
    { drawRect: { left: 0, top: 20, right: "@level", bottom: 30 } }] } }] });

const a = convertWithSymbols(JSON.stringify(doc({ level: 30 })));
const id = a.symbols.variables.level;
assert.ok(writes(a.bytes, FLOAT_CONSTANT, id), "the declared number keeps its id");
assert.ok(writes(a.bytes, TOUCH_EXPRESSION, id), "the drag writes into the declared number");

// A formula is not a value a drag can own: the name is rebound to the drag's own id.
const b = convertWithSymbols(JSON.stringify(doc({ base: 30, level: "@base + 1" })));
assert.ok(writes(b.bytes, TOUCH_EXPRESSION, b.symbols.variables.level), "the name is the drag's value afterwards");
assert.ok(!writes(b.bytes, FLOAT_CONSTANT, b.symbols.variables.level), "and it is a new id, not a declared constant");
console.log("check-touch-into: ok");

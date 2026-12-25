package com.script

import com.script.rhino.RhinoScriptEngine
import org.htmlunit.corejs.javascript.Context

inline fun buildScriptBindings(block: (bindings: ScriptBindings) -> Unit): ScriptBindings {
    RhinoScriptEngine.initialize() // 必须早于 ScriptBindings 的类初始化，见 RhinoScriptEngine 的 init
    val bindings = ScriptBindings()
    Context.enter()
    try {
        block(bindings)
    } finally {
        Context.exit()
    }
    return bindings
}

/***** BEGIN LICENSE BLOCK *****
 * Version: EPL 2.0/GPL 2.0/LGPL 2.1
 *
 * The contents of this file are subject to the Eclipse Public
 * License Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of
 * the License at http://www.eclipse.org/legal/epl-v20.html
 *
 * Software distributed under the License is distributed on an "AS
 * IS" basis, WITHOUT WARRANTY OF ANY KIND, either express or
 * implied. See the License for the specific language governing
 * rights and limitations under the License.
 *
 * Copyright (C) 2025 JRuby contributors
 *
 * Alternatively, the contents of this file may be used under the terms of
 * either of the GNU General Public License Version 2 or later (the "GPL"),
 * or the GNU Lesser General Public License Version 2.1 or later (the "LGPL"),
 * in which case the provisions of the GPL or the LGPL are applicable instead
 * of those above. If you wish to allow use of your version of this file only
 * under the terms of either the GPL or the LGPL, and not to allow others to
 * use your version of this file under the terms of the EPL, indicate your
 * decision by deleting the provisions above and replace them with the notice
 * and other provisions required by the GPL or the LGPL. If you do not delete
 * the provisions above, a recipient may use your version of this file under
 * the terms of any one of the EPL, the GPL or the LGPL.
 ***** END LICENSE BLOCK *****/

package org.jruby.runtime.invokedynamic;

import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.SwitchPoint;

import static java.lang.invoke.MethodHandles.guardWithTest;
import static java.lang.invoke.MethodHandles.insertArguments;
import static java.lang.invoke.MethodType.methodType;

import com.headius.invokebinder.Binder;
import org.jruby.RubyClass;
import org.jruby.RubyFixnum;
import org.jruby.RubyModule;
import org.jruby.RubyString;
import org.jruby.ir.targets.simple.NormalInvokeSite;
import org.jruby.runtime.CallType;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.builtin.IRubyObject;
import org.jruby.util.CodegenUtils;
import org.jruby.util.cli.Options;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;

/**
 * Binds calls to the builtin String#setbyte to a direct method handle when the receiver is a RubyString
 * and both arguments are Fixnums. Byte-at-a-time writes are common in Ruby code that fills image buffers,
 * and the generic invocation path costs several times more than the write itself.
 */
public class StringLinker {
    public static final Handle SETBYTE_BOOTSTRAP = new Handle(
            Opcodes.H_INVOKESTATIC,
            CodegenUtils.p(StringLinker.class),
            "setbyteBootstrap",
            CodegenUtils.sig(CallSite.class, MethodHandles.Lookup.class, String.class, MethodType.class, int.class, String.class, int.class),
            false);

    private static final MethodHandle SETBYTE = Binder
            .from(methodType(IRubyObject.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, IRubyObject.class, IRubyObject.class, JRubyCallSite.class, int.class))
            .invokeStaticQuiet(MethodHandles.lookup(), StringLinker.class, "setbyte");

    private static final MethodHandle SETBYTE_FAST = Binder
            .from(methodType(IRubyObject.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, IRubyObject.class, IRubyObject.class))
            .invokeStaticQuiet(MethodHandles.lookup(), StringLinker.class, "setbyteFast");

    private static final MethodHandle SETBYTE_TEST = Binder
            .from(methodType(boolean.class, ThreadContext.class, IRubyObject.class, IRubyObject.class, IRubyObject.class, IRubyObject.class, RubyClass.class))
            .invokeStaticQuiet(MethodHandles.lookup(), StringLinker.class, "setbyteTest");

    public static CallSite setbyteBootstrap(MethodHandles.Lookup lookup, String name, MethodType type, int flags, String file, int line) {
        JRubyCallSite site = new JRubyCallSite(lookup, type, CallType.NORMAL, file, line, "setbyte");
        site.setTarget(insertArguments(SETBYTE, 5, site, flags));
        return site;
    }

    public static IRubyObject setbyte(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject index, IRubyObject value, JRubyCallSite site, int flags) throws Throwable {
        MethodHandle fallback = NormalInvokeSite.newSite(MethodHandles.lookup(), site.name, site.type(), false, flags, site.file(), site.line()).dynamicInvoker();
        RubyModule.SwitchPointCacheEntry entry = searchWithCache(site, caller, self.getMetaClass());

        MethodHandle target;

        if (self instanceof RubyString && entry != null && entry.method.isBuiltin()) {
            MethodHandle receiverClassTest = insertArguments(SETBYTE_TEST, 5, self.getMetaClass());
            target = guardWithTest(receiverClassTest, SETBYTE_FAST, relinkOrFallback(site, fallback, flags));

            for (SwitchPoint switchPoint : entry.switchPoints) {
                target = switchPoint.guardWithTest(target, relinkOrFallback(site, fallback, flags));
            }
        } else {
            target = fallback;
        }

        site.setTarget(target);

        return (IRubyObject) target.invokeWithArguments(context, caller, self, index, value);
    }

    static boolean setbyteTest(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject index, IRubyObject value, RubyClass receiverClass) {
        return self.getMetaClass() == receiverClass && index instanceof RubyFixnum && value instanceof RubyFixnum;
    }

    static IRubyObject setbyteFast(ThreadContext context, IRubyObject caller, IRubyObject self, IRubyObject index, IRubyObject value) {
        return ((RubyString) self).setbyteFixnum(context, (RubyFixnum) index, (RubyFixnum) value);
    }

    private static MethodHandle relinkOrFallback(JRubyCallSite site, MethodHandle fallback, int flags) {
        return site.binds++ < Options.INVOKEDYNAMIC_MAXFAIL.load() ? insertArguments(SETBYTE, 5, site, flags) : fallback;
    }

    private static RubyModule.SwitchPointCacheEntry searchWithCache(JRubyCallSite site, IRubyObject caller, RubyClass selfClass) {
        RubyModule.SwitchPointCacheEntry entry = site.entry;
        if (!entry.typeOk(selfClass)) {
            entry = selfClass.search(site.name);
            if (InvokeDynamicSupport.methodMissing(entry, site.callType, site.name, caller)) {
                return null;
            }
            site.entry = entry;
        }
        return entry;
    }
}

package org.jruby.ir.instructions;

import org.jruby.ir.IRVisitor;
import org.jruby.ir.Operation;
import org.jruby.ir.persistence.IRReaderDecoder;
import org.jruby.ir.persistence.IRWriterEncoder;
import org.jruby.ir.transformations.inlining.CloneInfo;

/**
 * Records the source span (byte offset and length in the parsed source) of the node which owns the
 * instructions that follow, typically a call. The interpreter stores it in the current backtrace frame so
 * that {@code Thread::Backtrace::Location#syntax_tree} can find the exact node which raised, like
 * {@link LineNumberInstr} does for the line.
 *
 * Only emitted by the Prism builder, since only Prism provides offsets matching the Prism gem.
 */
public class SourceSpanInstr extends NoOperandInstr implements FixedArityInstr {
    public final int startOffset;
    public final int length;

    public SourceSpanInstr(int startOffset, int length) {
        super(Operation.SOURCE_SPAN);

        this.startOffset = startOffset;
        this.length = length;
    }

    @Override
    public String[] toStringNonOperandArgs() {
        return new String[] {"start: " + startOffset, "length: " + length};
    }

    @Override
    public Instr clone(CloneInfo ii) {
        // Immutable and cannot change control flow, so it can be shared, like LineNumberInstr.
        return this;
    }

    @Override
    public void encode(IRWriterEncoder e) {
        super.encode(e);
        e.encode(startOffset);
        e.encode(length);
    }

    public static SourceSpanInstr decode(IRReaderDecoder d) {
        return new SourceSpanInstr(d.decodeInt(), d.decodeInt());
    }

    @Override
    public void visit(IRVisitor visitor) {
        visitor.SourceSpanInstr(this);
    }
}

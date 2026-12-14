package org.jruby.util.io;

import java.nio.channels.SocketChannel;
import java.util.BitSet;

import jnr.enxio.channels.Native;
import org.jruby.Ruby;
import org.jruby.RubyArray;
import org.jruby.RubyIO;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.builtin.IRubyObject;
import org.jruby.util.TypeConverter;

import static org.jruby.api.Create.newArray;
import static org.jruby.api.Create.newEmptyArray;

/**
 * IO.select with a zero timeout, done with a single poll(2) over the descriptors.
 *
 * A zero-timeout select cannot block, so it needs none of the selector registration that makes a blocking one
 * interruptible, and that registration dominates its cost. Event loops such as io-event's select backend make
 * this call on every turn.
 */
final class PollSelect {
    // IO.select still works through the selectors without it
    private static final boolean SUPPORTED = Native.isPollSupported();

    /**
     * @return the select result, or null if some IO cannot be polled this way and the caller must select instead
     */
    static IRubyObject selectNow(ThreadContext context, IRubyObject read, IRubyObject write, IRubyObject except) {
        Ruby runtime = context.runtime;
        if (!runtime.getPosix().isNative()) return null;

        if (!SUPPORTED) return null;

        // copies, since a #to_io below may change the arrays
        IRubyObject[] reads = read.isNil() ? IRubyObject.NULL_ARRAY : read.convertToArray().toJavaArray(context);
        IRubyObject[] writes = write.isNil() ? IRubyObject.NULL_ARRAY : write.convertToArray().toJavaArray(context);

        int readCount = reads.length;
        int writeCount = writes.length;
        int count = readCount + writeCount;
        if (count == 0) return null;

        int[] fds = new int[count];
        boolean[] pending = new boolean[readCount];

        for (int i = 0; i < readCount; i++) {
            OpenFile fptr = TypeConverter.ioGetIO(runtime, reads[i]).getOpenFileChecked();
            int fd = pollable(fptr.fd());
            if (fd < 0) return null;

            fds[i] = fd;
            pending[i] = fptr.READ_DATA_PENDING() || fptr.READ_CHAR_PENDING();
        }

        for (int i = 0; i < writeCount; i++) {
            RubyIO writeIO = TypeConverter.ioGetIO(runtime, writes[i]).GetWriteIO();
            ChannelFD channelFD = writeIO.getOpenFileChecked().fd();
            int fd = pollable(channelFD);
            if (fd < 0) return null;

            // the selector path finishes a pending connect once it is writable, or hands its error to the socket
            if (channelFD.ch instanceof SocketChannel socketChannel && socketChannel.isConnectionPending()) return null;

            fds[readCount + i] = fd;
        }

        // only exceptional conditions go unreported, as with our selectors
        SelectExecutor.checkExcept(runtime, except);

        short[] events = new short[count];
        short[] revents = new short[count];
        for (int i = 0; i < count; i++) events[i] = i < readCount ? Native.POLLIN : Native.POLLOUT;

        if (Native.poll(fds, events, revents, 0) < 0) return null; // let the selector path report the error

        // macOS answers a descriptor given twice in only one of its pollfds, so go by descriptor
        BitSet readable = readyFds(fds, revents, 0, readCount, Native.POLLIN);
        BitSet writable = readyFds(fds, revents, readCount, count, Native.POLLOUT);

        RubyArray<?> readReady = newEmptyArray(context);
        for (int i = 0; i < readCount; i++) {
            if (pending[i] || readable.get(fds[i])) readReady.append(context, reads[i]);
        }

        RubyArray<?> writeReady = newEmptyArray(context);
        for (int i = 0; i < writeCount; i++) {
            if (writable.get(fds[readCount + i])) writeReady.append(context, writes[i]);
        }

        if (readReady.isEmpty() && writeReady.isEmpty()) return context.nil;

        return newArray(context, readReady, writeReady, newEmptyArray(context));
    }

    // poll(2) reports hangups and errors whatever was asked for, and select(2) counts those descriptors as ready
    private static BitSet readyFds(int[] fds, short[] revents, int from, int to, short events) {
        BitSet ready = new BitSet();
        for (int i = from; i < to; i++) {
            if ((revents[i] & (events | Native.POLLHUP | Native.POLLERR | Native.POLLNVAL)) != 0) ready.set(fds[i]);
        }
        return ready;
    }

    // a descriptor poll can watch the way our selectors would, or -1
    private static int pollable(ChannelFD fd) {
        // unselectable channels, such as files, count as always ready, which the selector path handles
        if (fd == null || fd.chSelect == null) return -1;

        return fd.realFileno;
    }
}

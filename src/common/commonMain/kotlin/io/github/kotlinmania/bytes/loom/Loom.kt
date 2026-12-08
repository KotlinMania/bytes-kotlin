// port-lint: source loom.rs
package io.github.kotlinmania.bytes.loom

import io.github.kotlinmania.portableatomic.AtomicUsize
import io.github.kotlinmania.portableatomic.Ordering
import io.github.kotlinmania.rustlang.core.mem.RustMutableReference
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.slice.getMut
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.getMut

public interface AtomicMut<T> {
    public fun <R> withMut(f: (RustMutableReference<MutPtr>) -> R): R
}

public fun <R> AtomicPtr.withMut(f: (RustMutableReference<MutPtr>) -> R): R = f(this.getMut())

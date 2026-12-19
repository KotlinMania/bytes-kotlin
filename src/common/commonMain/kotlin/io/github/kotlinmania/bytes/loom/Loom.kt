// port-lint: source loom.rs
package io.github.kotlinmania.bytes.loom

import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.MutRef
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.getMut

public interface AtomicMut<T> {
    public fun <R> withMut(f: (MutRef<MutPtr>) -> R): R
}

public fun <R> AtomicPtr.withMut(f: (MutRef<MutPtr>) -> R): R = f((this.getMut()).let { ref -> MutRef(ref.pointer.rawAddress, ref.layout) })

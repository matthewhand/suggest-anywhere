package android.media

import android.graphics.PixelFormat
import java.nio.ByteBuffer

/** Synthetic RGBA image in the framework package so it can implement the package-private Image constructor. */
class SyntheticImage(private val w:Int, private val h:Int, black:Boolean, stride:Int=4): Image() {
    private val row=w*4+8
    private val bytes=ByteBuffer.allocate(row*h).apply {
        for(y in 0 until h) for(x in 0 until w) {
            val base=y*row+x*4
            val v:Byte=if(!black && x>w/2) -1 else 0
            put(base,v);put(base+1,v);put(base+2,v);put(base+3,-1)
        }
    }
    var released=false
    private val plane=object:Image.Plane(){
        override fun getPixelStride()=stride
        override fun getRowStride()=row
        override fun getBuffer():ByteBuffer=bytes
    }
    override fun getFormat()=PixelFormat.RGBA_8888
    override fun getWidth()=w
    override fun getHeight()=h
    override fun getTimestamp()=1L
    override fun getPlanes():Array<Image.Plane> = arrayOf(plane)
    override fun close() {released=true}
}

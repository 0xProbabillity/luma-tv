package dev.luma.tv;

import java.nio.charset.StandardCharsets;

/** A small QR code encoder (ISO/IEC 18004, versions 1 to 10) for the phone remote's address. Text made only of
 *  QR's alphanumeric set (0-9 A-Z space $%*+-./:) is packed in alphanumeric mode, anything else as bytes; the
 *  smallest version that fits is chosen and the mask with the lowest penalty. modules[y][x] is true for dark. */
final class Qr {
    static final int L=0,M=1,Q=2,H=3;
    private static final int[][] ECC_PER_BLOCK={
        {7,10,15,20,26,18,20,24,30,18},{10,16,26,18,24,16,18,22,22,26},{13,22,18,26,18,24,18,22,20,24},{17,28,22,16,22,28,26,26,24,28}};
    private static final int[][] BLOCKS={
        {1,1,1,1,1,2,2,2,2,4},{1,1,1,2,2,4,4,4,5,5},{1,1,2,2,4,4,6,6,8,8},{1,1,2,4,4,4,5,6,8,8}};
    private static final int[] FORMAT_ECL={1,0,3,2};
    private static final String ALNUM="0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ $%*+-./:";

    final int size;
    final boolean[][] modules;
    private final boolean[][] function;

    private Qr(int version){size=version*4+17;modules=new boolean[size][size];function=new boolean[size][size];}

    static Qr encode(String text,int ecl){
        boolean alnum=true;for(int i=0;i<text.length();i++)if(ALNUM.indexOf(text.charAt(i))<0){alnum=false;break;}
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);
        for(int version=1;version<=10;version++){
            int capacity=dataCodewords(version,ecl)*8;
            int countBits=alnum?(version<=9?9:11):(version<=9?8:16);
            int used=4+countBits+(alnum?text.length()/2*11+text.length()%2*6:bytes.length*8);
            if(used>capacity)continue;
            Bits bits=new Bits(capacity);
            if(alnum){bits.add(2,4);bits.add(text.length(),countBits);
                for(int i=0;i+1<text.length();i+=2)bits.add(ALNUM.indexOf(text.charAt(i))*45+ALNUM.indexOf(text.charAt(i+1)),11);
                if(text.length()%2==1)bits.add(ALNUM.indexOf(text.charAt(text.length()-1)),6);}
            else{bits.add(4,4);bits.add(bytes.length,countBits);for(byte b:bytes)bits.add(b&0xFF,8);}
            bits.add(0,Math.min(4,capacity-bits.length));
            bits.add(0,(8-bits.length%8)%8);
            for(int pad=0xEC;bits.length<capacity;pad^=0xEC^0x11)bits.add(pad,8);
            Qr qr=new Qr(version);qr.draw(version,ecl,qr.interleave(version,ecl,bits.bytes()));return qr;
        }
        throw new IllegalArgumentException("Text too long for a QR code: "+text.length());
    }

    private static int rawModules(int v){int r=(16*v+128)*v+64;if(v>=2){int n=v/7+2;r-=(25*n-10)*n-55;if(v>=7)r-=36;}return r;}
    private static int dataCodewords(int v,int ecl){return rawModules(v)/8-ECC_PER_BLOCK[ecl][v-1]*BLOCKS[ecl][v-1];}

    private byte[] interleave(int version,int ecl,byte[] data){
        int blocks=BLOCKS[ecl][version-1],ecc=ECC_PER_BLOCK[ecl][version-1],raw=rawModules(version)/8;
        int shortBlocks=blocks-raw%blocks,shortLen=raw/blocks;
        byte[][] out=new byte[blocks][];byte[] divisor=divisor(ecc);
        for(int i=0,k=0;i<blocks;i++){
            int len=shortLen-ecc+(i<shortBlocks?0:1);
            byte[] dat=new byte[len];System.arraycopy(data,k,dat,0,len);k+=len;
            byte[] rem=remainder(dat,divisor);
            byte[] block=new byte[shortLen+1];System.arraycopy(dat,0,block,0,len);System.arraycopy(rem,0,block,block.length-ecc,ecc);
            out[i]=block;
        }
        byte[] result=new byte[raw];int n=0;
        for(int i=0;i<shortLen+1;i++)for(int j=0;j<blocks;j++)if(i!=shortLen-ecc||j>=shortBlocks)result[n++]=out[j][i];
        return result;
    }
    private static int mul(int x,int y){int z=0;for(int i=7;i>=0;i--){z=(z<<1)^((z>>>7)*0x11D);z^=((y>>>i)&1)*x;}return z;}
    private static byte[] divisor(int degree){
        byte[] r=new byte[degree];r[degree-1]=1;int root=1;
        for(int i=0;i<degree;i++){for(int j=0;j<degree;j++){r[j]=(byte)mul(r[j]&0xFF,root);if(j+1<degree)r[j]^=r[j+1];}root=mul(root,2);}
        return r;
    }
    private static byte[] remainder(byte[] data,byte[] divisor){
        byte[] r=new byte[divisor.length];
        for(byte b:data){int f=(b^r[0])&0xFF;System.arraycopy(r,1,r,0,r.length-1);r[r.length-1]=0;for(int i=0;i<r.length;i++)r[i]^=(byte)mul(divisor[i]&0xFF,f);}
        return r;
    }

    private void set(int x,int y,boolean dark){modules[y][x]=dark;function[y][x]=true;}
    private void draw(int version,int ecl,byte[] codewords){
        for(int i=0;i<size;i++){set(6,i,i%2==0);set(i,6,i%2==0);}
        finder(3,3);finder(size-4,3);finder(3,size-4);
        if(version>=2){
            int n=version/7+2,step=(version*4+n*2+1)/(n*2-2)*2;int[] pos=new int[n];pos[0]=6;
            for(int i=n-1,p=size-7;i>=1;i--,p-=step)pos[i]=p;
            for(int i=0;i<n;i++)for(int j=0;j<n;j++){
                if(i==0&&j==0||i==0&&j==n-1||i==n-1&&j==0)continue;
                for(int dy=-2;dy<=2;dy++)for(int dx=-2;dx<=2;dx++)set(pos[i]+dx,pos[j]+dy,Math.max(Math.abs(dx),Math.abs(dy))!=1);
            }
        }
        format(ecl,0);
        if(version>=7){
            int rem=version;for(int i=0;i<12;i++)rem=(rem<<1)^((rem>>>11)*0x1F25);int bits=version<<12|rem;
            for(int i=0;i<18;i++){boolean b=((bits>>>i)&1)!=0;int a=size-11+i%3,c=i/3;set(a,c,b);set(c,a,b);}
        }
        int i=0;
        for(int right=size-1;right>=1;right-=2){
            if(right==6)right=5;
            for(int vert=0;vert<size;vert++)for(int j=0;j<2;j++){
                int x=right-j;boolean up=((right+1)&2)==0;int y=up?size-1-vert:vert;
                if(!function[y][x]&&i<codewords.length*8){modules[y][x]=((codewords[i>>>3]>>>(7-(i&7)))&1)!=0;i++;}
            }
        }
        int best=0,bestPenalty=Integer.MAX_VALUE;
        for(int mask=0;mask<8;mask++){applyMask(mask);format(ecl,mask);int p=penalty();if(p<bestPenalty){best=mask;bestPenalty=p;}applyMask(mask);}
        applyMask(best);format(ecl,best);
    }
    private void finder(int cx,int cy){
        for(int dy=-4;dy<=4;dy++)for(int dx=-4;dx<=4;dx++){int x=cx+dx,y=cy+dy;if(x<0||y<0||x>=size||y>=size)continue;
            int d=Math.max(Math.abs(dx),Math.abs(dy));set(x,y,d!=2&&d!=4);}
    }
    private void format(int ecl,int mask){
        int data=FORMAT_ECL[ecl]<<3|mask,rem=data;for(int i=0;i<10;i++)rem=(rem<<1)^((rem>>>9)*0x537);
        int bits=(data<<10|rem)^0x5412;
        for(int i=0;i<=5;i++)set(8,i,bit(bits,i));
        set(8,7,bit(bits,6));set(8,8,bit(bits,7));set(7,8,bit(bits,8));
        for(int i=9;i<15;i++)set(14-i,8,bit(bits,i));
        for(int i=0;i<8;i++)set(size-1-i,8,bit(bits,i));
        for(int i=8;i<15;i++)set(8,size-15+i,bit(bits,i));
        set(8,size-8,true);
    }
    private static boolean bit(int x,int i){return ((x>>>i)&1)!=0;}
    private void applyMask(int mask){
        for(int y=0;y<size;y++)for(int x=0;x<size;x++){
            if(function[y][x])continue;boolean flip;
            switch(mask){
                case 0:flip=(x+y)%2==0;break;case 1:flip=y%2==0;break;case 2:flip=x%3==0;break;case 3:flip=(x+y)%3==0;break;
                case 4:flip=(x/3+y/2)%2==0;break;case 5:flip=x*y%2+x*y%3==0;break;case 6:flip=(x*y%2+x*y%3)%2==0;break;
                default:flip=((x+y)%2+x*y%3)%2==0;
            }
            if(flip)modules[y][x]=!modules[y][x];
        }
    }
    private boolean at(int x,int y,boolean column){return column?modules[x][y]:modules[y][x];}
    private int penalty(){
        int p=0,dark=0;
        for(int pass=0;pass<2;pass++){boolean column=pass==1;
            for(int y=0;y<size;y++){
                int run=1;
                for(int x=1;x<=size;x++){
                    if(x<size&&at(x,y,column)==at(x-1,y,column))run++;
                    else{if(run>=5)p+=3+run-5;run=1;}
                }
                // 1:1:3:1:1 finder-like runs with four light modules on one side (outside the symbol counts as light).
                for(int x=-4;x<size;x++){
                    if(lightRun(x,y,4,column)&&pattern(x+4,y,column))p+=40;
                    else if(pattern(x,y,column)&&lightRun(x+7,y,4,column))p+=40;
                }
            }
        }
        for(int y=0;y<size;y++)for(int x=0;x<size;x++){
            if(modules[y][x])dark++;
            if(x<size-1&&y<size-1){boolean c=modules[y][x];if(c==modules[y][x+1]&&c==modules[y+1][x]&&c==modules[y+1][x+1])p+=3;}
        }
        int total=size*size,k=(Math.abs(dark*20-total*10)+total-1)/total-1;if(k>0)p+=k*10;
        return p;
    }
    private boolean dark(int x,int y,boolean column){return x>=0&&x<size&&at(x,y,column);}
    private boolean lightRun(int x,int y,int n,boolean column){for(int i=0;i<n;i++)if(dark(x+i,y,column))return false;return true;}
    private boolean pattern(int x,int y,boolean column){
        if(x<0||x+7>size)return false;boolean[] want={true,false,true,true,true,false,true};
        for(int i=0;i<7;i++)if(dark(x+i,y,column)!=want[i])return false;return true;
    }
    /** The three finder patterns (and their separators) are drawn as shapes of their own by a styled renderer. */
    boolean inFinder(int x,int y){return x<8&&y<8||x>=size-8&&y<8||x<8&&y>=size-8;}

    private static final class Bits {
        final byte[] data;int length;
        Bits(int capacity){data=new byte[(capacity+7)/8];}
        void add(int value,int count){for(int i=count-1;i>=0;i--){if(((value>>>i)&1)!=0)data[length>>>3]|=(byte)(0x80>>>(length&7));length++;}}
        byte[] bytes(){return data;}
    }
}

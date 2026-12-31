package lab.modelcore;

import java.io.*;
import java.util.*;
import lab.modelcore.api.BindingOptions;
import lab.modelcore.api.EntityAttachment;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.LivingEntity;
import org.bukkit.persistence.PersistentDataType;

/** The only durable binding data. Neither callbacks nor any playback or connection state are encoded. */
record BindingDeclaration(UUID host,String owner,String model,BindingOptions options,boolean requiresPolicy,
                          Map<String,Double> variables) {
    static final NamespacedKey KEY=new NamespacedKey("modelcore","binding");
    private static final int VERSION=1, MAX_BYTES=8192;

    BindingDeclaration {
        Objects.requireNonNull(host);
        if(owner.isBlank() || owner.length()>128 || owner.chars().anyMatch(Character::isISOControl)
                || !model.matches("[a-zA-Z0-9_.-]{1,256}") || !options.persistent()
                || options.mode()==BindingOptions.Mode.REPLACE && !requiresPolicy || variables.size()>64)
            throw new IllegalArgumentException("Invalid persistent binding");
        variables=Map.copyOf(variables);
        variables.forEach((key,value)->{
            if(!key.matches("[a-z_][a-z0-9_]{0,63}") || !Double.isFinite(value))
                throw new IllegalArgumentException("Invalid persistent variable");
        });
        options=options.withPolicy(null);
    }

    byte[] bytes() {
        try {
            var buffer=new ByteArrayOutputStream();
            var out=new DataOutputStream(buffer);
            out.writeInt(VERSION);
            out.writeLong(host.getMostSignificantBits());
            out.writeLong(host.getLeastSignificantBits());
            out.writeUTF(owner);
            out.writeUTF(model);
            out.writeUTF(options.key());
            out.writeUTF(options.mode().name());
            out.writeFloat(options.scale());
            out.writeBoolean(options.migrate());
            out.writeBoolean(requiresPolicy);
            out.writeByte(options.deathTicks());
            var at=options.attachment();
            out.writeDouble(at.side()); out.writeDouble(at.up()); out.writeDouble(at.forward());
            out.writeBoolean(at.followPitch());
            out.writeByte(at.interpolationTicks());
            out.writeByte(variables.size());
            for(var entry:new TreeMap<>(variables).entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeDouble(entry.getValue());
            }
            if(buffer.size()>MAX_BYTES) throw new IllegalArgumentException("Binding exceeds PDC limit");
            return buffer.toByteArray();
        } catch(IOException e) { throw new UncheckedIOException(e); }
    }
    static BindingDeclaration parse(byte[] bytes) {
        if(bytes.length>MAX_BYTES) throw new IllegalArgumentException("Binding exceeds PDC limit");
        try {
            var in=new DataInputStream(new ByteArrayInputStream(bytes));
            if(in.readInt()!=VERSION) throw new IllegalArgumentException("Unsupported binding format");
            var id=new UUID(in.readLong(),in.readLong());
            String owner=in.readUTF(),model=in.readUTF(),key=in.readUTF();
            var mode=BindingOptions.Mode.valueOf(in.readUTF());
            float scale=in.readFloat();
            boolean migrate=in.readBoolean(),policy=in.readBoolean();
            int death=in.readUnsignedByte();
            var attachment=new EntityAttachment(in.readDouble(),in.readDouble(),in.readDouble(),in.readBoolean(),
                in.readUnsignedByte());
            var options=new BindingOptions(key,mode,attachment,scale,migrate,true,null,death);
            int count=in.readUnsignedByte();
            if(count>64) throw new IllegalArgumentException("Too many binding variables");
            var variables=new HashMap<String,Double>();
            for(int i=0;i<count;i++) if(variables.put(in.readUTF(),in.readDouble())!=null)
                throw new IllegalArgumentException("Duplicate binding variable");
            var result=new BindingDeclaration(id,owner,model,options,policy,variables);
            if(in.available()!=0 || !Arrays.equals(bytes,result.bytes()))
                throw new IllegalArgumentException("Noncanonical binding data");
            return result;
        } catch(IOException e) { throw new IllegalArgumentException("Corrupt persistent binding",e); }
    }
    static BindingDeclaration read(LivingEntity host) {
        var data=host.getPersistentDataContainer();
        if(!data.has(KEY)) return null;
        var bytes=data.get(KEY,PersistentDataType.BYTE_ARRAY);
        if(bytes==null) throw new IllegalArgumentException("Invalid binding PDC type");
        var value=parse(bytes);
        if(!host.getUniqueId().equals(value.host)) throw new IllegalArgumentException("Wrong binding host");
        return value;
    }
    static void write(LivingEntity host,BindingDeclaration expected,BindingDeclaration next) {
        if(!Objects.equals(expected,read(host))) throw new IllegalStateException("Binding declaration changed");
        var data=host.getPersistentDataContainer();
        if(next==null) data.remove(KEY);
        else data.set(KEY,PersistentDataType.BYTE_ARRAY,next.bytes());
    }
}

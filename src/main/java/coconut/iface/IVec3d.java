package coconut.iface;

import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Vec3i;
import org.joml.Vector3d;

public interface IVec3d {
    Vec3d coconut$set(double d, double e, double f);

    default Vec3d coconut$set(Vec3i vec) {
        return this.coconut$set(vec.getX(), vec.getY(), vec.getZ());
    }

    default Vec3d coconut$set(Vector3d vec) {
        return this.coconut$set(vec.x, vec.y, vec.z);
    }

    default Vec3d coconut$set(Vec3d pos) {
        return this.coconut$set(pos.x, pos.y, pos.z);
    }

    Vec3d coconut$setXZ(double d, double e);

    Vec3d coconut$setY(double d);
}

// AquaScan core: flattening bent sheets from the shape of their four sides.
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <vector>

#include "aquascan/image.h"
#include "aquascan/warp.h"

namespace aq {

// Sides of a page in photo pixels: top TL->TR, right TR->BR, bottom BL->BR,
// left TL->BL, evenly spaced.
constexpr int kCurvePoints = 17;
struct PageSides {
    PointF p[4][kCurvePoints];
};

// Where every part of a bent sheet is in the photo: a grid over the flat
// sheet, x along the top edge, y down, both 0..1 at equal paper distances.
struct SheetMap {
    static constexpr int kGrid = 33;
    std::vector<PointF> node;  // kGrid x kGrid, empty when the sheet cannot be flattened this way
    double aspect = 0;         // width / height of the paper
    double misfit = 0;         // how far the sides are from a sheet bent one way, share of the photo's diagonal

    bool empty() const { return node.empty(); }
    PointF at(double x, double y) const;
};

// A sheet of paper bends without stretching, nearly always in one direction.
// Finds the camera pose and the bend whose picture matches the four sides
// (focal_px is the lens focal length in photo pixels), then corrects what is
// left over. Sides that no such bend explains are straightened and the inside
// follows them. Empty when the sides make no sensible sheet at all.
SheetMap flatten_sheet(const PageSides& sides, int photo_width, int photo_height, double focal_px);

// Mesh for warp_with_mesh. out_w and out_h are the size after `turns`
// clockwise quarter turns.
WarpMesh sheet_mesh(const SheetMap& sheet, int out_w, int out_h, int turns);

}  // namespace aq

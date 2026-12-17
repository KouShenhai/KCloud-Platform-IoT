#include <opencv2/opencv.hpp>
#include <iostream>

int main() {
    cv::Mat img(100, 100, CV_8UC3, cv::Scalar(0, 0, 255));
    std::cout << "OpenCV version: " << CV_VERSION << std::endl;
    std::cout << "Mat size: " << img.cols << "x" << img.rows << std::endl;
    return 0;
}
